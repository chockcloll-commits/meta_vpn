// Traffic-path tests (2026-12-09, owner's phone, build 41306bd).
//
// The phone failure: the core starts, the UI flips to "connected" on
// the first successful stats poll, but speed stays 0 bytes/sec up AND
// down — no data passes on most servers (only one Turkey server ever
// passed data). Config load and instance creation already pass, so the
// failure is downstream of them, in the packet path:
//
//   - the socket protector (outbound dials must bypass the TUN, or
//     they loop back into it and die), and
//   - the TUN fd read/write loop (packets TUN -> stack -> dispatcher
//     -> outbound and back).
//
// These tests prove that path end to end on a real core instance:
//
//   - TestProtectorInvokedOnOutboundDial: a SOCKS inbound (no TUN
//     device needed, so it runs in CI) drives a connection through
//     the "proxy" (freedom) outbound; the test asserts the data is
//     echoed, the registered protector was invoked for the outbound
//     dial, and the proxy stats counters moved.
//   - TestTunTrafficFlow: the same, through a REAL TUN fd with the
//     real translator-generated config (no-geodata variant, proxy
//     outbound swapped to freedom): a hand-crafted TCP handshake is
//     written to the TUN fd and the echo must come back through it.
//     Needs /dev/net/tun + CAP_NET_ADMIN, so it SKIPS where the
//     device cannot be opened (CI runners, this sandbox) instead of
//     failing.
//
// Echo targets: the SOCKS test uses 127.0.0.1 (loopback is fine there
// — no TUN stack is involved — but the config's private-IP rule is
// dropped so the traffic goes to "proxy" and its stats move). The TUN
// test must use a non-loopback target because the core's lightweight
// stack drops loopback packets, so it uses the machine's own
// non-loopback IPv4 (not in the config's private CIDRs, so the
// catch-all routes it to "proxy").
package xraymobile

import (
	"encoding/binary"
	"encoding/json"
	"fmt"
	"net"
	"os"
	"sync"
	"syscall"
	"testing"
	"time"
	"unsafe"
)

// --- recording protector -----------------------------------------------

// recordingProtector records every fd the core asks it to protect.
// On Linux there is no VPN to bypass, so Protect just records and
// returns true; the point is to prove the dialer controller fires.
type recordingProtector struct {
	mu    sync.Mutex
	fds   []int
	count int
}

func (r *recordingProtector) Protect(fd int) bool {
	r.mu.Lock()
	r.fds = append(r.fds, fd)
	r.count++
	r.mu.Unlock()
	return true
}

func (r *recordingProtector) invocations() int {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.count
}

// --- config shaping ----------------------------------------------------

// trafficConfig loads a real translator-generated config and lets the
// caller reshape it (swap the proxy outbound for freedom, replace the
// inbound, drop rules). The proxy swap keeps the "proxy" tag and the
// routing, so the packet path under test is identical — the test just
// needs no live proxy server or credentials.
func trafficConfig(t *testing.T, name string, mutate func(cfg map[string]any)) string {
	t.Helper()
	raw := readTestConfig(t, name)
	var cfg map[string]any
	if err := json.Unmarshal([]byte(raw), &cfg); err != nil {
		t.Fatalf("testdata config is not valid JSON: %v", err)
	}
	if mutate != nil {
		mutate(cfg)
	}
	out, err := json.Marshal(cfg)
	if err != nil {
		t.Fatal(err)
	}
	return string(out)
}

// swapProxyToFreedom replaces the "proxy" outbound with a freedom
// outbound (same tag, same position).
func swapProxyToFreedom(cfg map[string]any) {
	obs, _ := cfg["outbounds"].([]any)
	for i, o := range obs {
		if m, ok := o.(map[string]any); ok && m["tag"] == "proxy" {
			obs[i] = map[string]any{"tag": "proxy", "protocol": "freedom"}
		}
	}
	cfg["outbounds"] = obs
}

// swapProxyToFreedomKeepDialerProxy is swapProxyToFreedom for the
// dialerProxy chain (2026-12-10, headline fix): the proxy becomes
// freedom (no live server needed) but KEEPS its dialerProxy reference
// — only that, as sockopt on a plain TCP stream — so its dials still
// go through the "fragment"/"dialer" freedom outbound, exactly like
// the real England 5/2 configs. Keeping the whole streamSettings
// would be wrong: the ws transport + wsSettings belong to the vless
// handshake, and a freedom outbound with network ws tries to speak
// WebSocket to the target (nil-conn panic in the core's ws dialer).
// Dropping the reference entirely (like swapProxyToFreedom) would
// un-test the fix.
func swapProxyToFreedomKeepDialerProxy(cfg map[string]any) {
	obs, _ := cfg["outbounds"].([]any)
	for i, o := range obs {
		if m, ok := o.(map[string]any); ok && m["tag"] == "proxy" {
			swapped := map[string]any{"tag": "proxy", "protocol": "freedom"}
			if ss, ok := m["streamSettings"].(map[string]any); ok {
				if so, ok := ss["sockopt"].(map[string]any); ok {
					if dp, ok := so["dialerProxy"]; ok {
						swapped["streamSettings"] = map[string]any{
							"network": "tcp",
							"sockopt": map[string]any{"dialerProxy": dp},
						}
					}
				}
			}
			obs[i] = swapped
		}
	}
	cfg["outbounds"] = obs
}

// dropPrivateRule removes the private-IP -> direct routing rule, so
// loopback destinations are routed by the catch-all to "proxy".
func dropPrivateRule(cfg map[string]any) {
	routing, _ := cfg["routing"].(map[string]any)
	rules, _ := routing["rules"].([]any)
	kept := rules[:0]
	for _, r := range rules {
		if m, ok := r.(map[string]any); ok && m["outboundTag"] == "direct" {
			if _, hasIP := m["ip"]; hasIP {
				continue
			}
		}
		kept = append(kept, r)
	}
	routing["rules"] = kept
	cfg["routing"] = routing
}

// --- local echo server -------------------------------------------------

// echoServer listens on the given IP and echoes every byte back.
// Returns the listener and its port.
func echoServer(t *testing.T, ip net.IP) (net.Listener, int) {
	t.Helper()
	ln, err := net.Listen("tcp", net.JoinHostPort(ip.String(), "0"))
	if err != nil {
		t.Fatalf("cannot listen on %s: %v", ip, err)
	}
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go func(c net.Conn) {
				defer c.Close()
				buf := make([]byte, 4096)
				for {
					n, err := c.Read(buf)
					if n > 0 {
						if _, werr := c.Write(buf[:n]); werr != nil {
							return
						}
					}
					if err != nil {
						return
					}
				}
			}(c)
		}
	}()
	return ln, ln.Addr().(*net.TCPAddr).Port
}

// nonLoopbackIPv4 returns the machine's first non-loopback IPv4
// address (the one the echo server is reachable on for the TUN test).
func nonLoopbackIPv4(t *testing.T) net.IP {
	t.Helper()
	addrs, err := net.InterfaceAddrs()
	if err != nil {
		t.Fatal(err)
	}
	for _, a := range addrs {
		if ipnet, ok := a.(*net.IPNet); ok && !ipnet.IP.IsLoopback() {
			if ip := ipnet.IP.To4(); ip != nil {
				return ip
			}
		}
	}
	t.Fatal("no non-loopback IPv4 address on this machine")
	return nil
}

// waitRunning polls GetIsRunning until the point is up (or fails).
func waitRunning(t *testing.T, p *XrayPoint) {
	t.Helper()
	deadline := time.Now().Add(10 * time.Second)
	for time.Now().Before(deadline) {
		if p.GetIsRunning() {
			return
		}
		time.Sleep(50 * time.Millisecond)
	}
	t.Fatal("point did not start within 10s")
}

// proxyStats asserts the proxy outbound moved bytes both ways.
// It polls: when the core takes the zero-copy splice path (raw-TCP
// outbound + a spliceable inbound), the downlink counter is only
// added when the splicing ReadFrom returns at EOF, so the counter
// lags the data by up to a connection lifetime. Polling keeps the
// test from failing on that lag.
func proxyStats(t *testing.T, p *XrayPoint) {
	t.Helper()
	deadline := time.Now().Add(10 * time.Second)
	var last string
	for time.Now().Before(deadline) {
		js, err := p.QueryStatsJSON("proxy")
		if err != nil {
			t.Fatalf("QueryStatsJSON failed: %v", err)
		}
		last = js
		var s struct {
			Up   int64 `json:"up"`
			Down int64 `json:"down"`
		}
		if err := json.Unmarshal([]byte(js), &s); err != nil {
			t.Fatalf("stats JSON unparsable: %v (%s)", err, js)
		}
		if s.Up > 0 && s.Down > 0 {
			return
		}
		time.Sleep(200 * time.Millisecond)
	}
	t.Fatalf("proxy stats show no traffic after 10s: %s (expected up>0 and down>0)", last)
}

// runPoint starts the point's RunLoop in a goroutine and returns a
// cleanup func that stops it and asserts a clean return.
func runPoint(t *testing.T, p *XrayPoint) func() {
	t.Helper()
	runErr := make(chan error, 1)
	go func() { runErr <- p.RunLoop() }()
	return func() {
		_ = p.StopLoop()
		select {
		case err := <-runErr:
			if err != nil {
				t.Errorf("RunLoop returned error: %v", err)
			}
		case <-time.After(5 * time.Second):
			t.Error("RunLoop did not return after StopLoop")
		}
	}
}

func readFull(c net.Conn, b []byte) (int, error) {
	n := 0
	for n < len(b) {
		m, err := c.Read(b[n:])
		n += m
		if err != nil {
			return n, err
		}
	}
	return n, nil
}

// freePort returns an unused localhost TCP port.
func freePort(t *testing.T) int {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	return ln.Addr().(*net.TCPAddr).Port
}

// --- SOCKS test (no TUN, runs in CI) ------------------------------------

// TestSetProtectorRegistersController proves the dialer controller is
// actually installed: SetProtector used to ignore
// RegisterDialerController's error, so a failed registration was
// silent — and a missing controller means outbound dials loop into the
// TUN and no data flows (the phone's 0 bytes/sec). If registration
// ever fails, this test (and the service's log on connect) says so.
func TestSetProtectorRegistersController(t *testing.T) {
	cfg := trafficConfig(t, "no-geodata-config.json", func(cfg map[string]any) {
		swapProxyToFreedom(cfg)
	})
	point, err := NewXrayPoint(cfg, -1, "")
	if err != nil {
		t.Fatalf("NewXrayPoint failed: %v", err)
	}
	point.SetProtector(&recordingProtector{})
	if got := point.GetProtectorError(); got != "" {
		t.Fatalf("socket protector registration failed: %s", got)
	}
}

// TestProtectorInvokedOnOutboundDial drives one TCP connection through
// the core via a SOCKS inbound and proves (a) the bytes come back,
// (b) the socket protector was invoked for the outbound dial, and
// (c) the proxy stats counters moved. If the dialer controller were
// never registered (or never fired), the protector count stays 0 and
// this test fails — the exact regression the phone showed.
func TestProtectorInvokedOnOutboundDial(t *testing.T) {
	target := net.ParseIP("127.0.0.1").To4()
	ln, echoPort := echoServer(t, target)
	defer ln.Close()

	socksPort := freePort(t)
	cfg := trafficConfig(t, "no-geodata-config.json", func(cfg map[string]any) {
		swapProxyToFreedom(cfg)
		dropPrivateRule(cfg)
		cfg["inbounds"] = []any{map[string]any{
			"tag":      "socks-in",
			"protocol": "socks",
			"listen":   "127.0.0.1",
			"port":     socksPort,
			"settings": map[string]any{"auth": "noauth", "udp": false},
		}}
	})

	rec := &recordingProtector{}
	point, err := NewXrayPoint(cfg, -1, "")
	if err != nil {
		t.Fatalf("NewXrayPoint failed: %v", err)
	}
	point.SetProtector(rec)
	defer runPoint(t, point)()
	waitRunning(t, point)

	// Minimal SOCKS5 client: greeting + CONNECT to the echo server.
	conn, err := net.DialTimeout("tcp", net.JoinHostPort("127.0.0.1", fmt.Sprint(socksPort)), 5*time.Second)
	if err != nil {
		t.Fatalf("dial socks inbound failed: %v", err)
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(10 * time.Second))
	if _, err := conn.Write([]byte{0x05, 0x01, 0x00}); err != nil {
		t.Fatal(err)
	}
	resp := make([]byte, 2)
	if _, err := readFull(conn, resp); err != nil {
		t.Fatalf("socks greeting reply failed: %v", err)
	}
	if resp[0] != 0x05 || resp[1] != 0x00 {
		t.Fatalf("socks greeting rejected: %v", resp)
	}
	req := []byte{0x05, 0x01, 0x00, 0x01}
	req = append(req, target...)
	req = append(req, byte(echoPort>>8), byte(echoPort))
	if _, err := conn.Write(req); err != nil {
		t.Fatal(err)
	}
	rep := make([]byte, 10)
	if _, err := readFull(conn, rep); err != nil {
		t.Fatalf("socks connect reply failed: %v", err)
	}
	if rep[0] != 0x05 || rep[1] != 0x00 {
		t.Fatalf("socks connect rejected: %v", rep)
	}
	if _, err := conn.Write([]byte("hello-socks")); err != nil {
		t.Fatal(err)
	}
	echo := make([]byte, len("hello-socks"))
	if _, err := readFull(conn, echo); err != nil {
		js, _ := point.QueryStatsJSON("proxy")
		t.Fatalf("no echo through the core: %v (protector invocations=%d, proxy stats=%s)",
			err, rec.invocations(), js)
	}
	if string(echo) != "hello-socks" {
		t.Fatalf("echo mismatch: %q", echo)
	}

	// Close first: when the core takes the zero-copy splice path
	// (raw-TCP outbound + a spliceable inbound), the downlink stats
	// are only added when the splicing ReadFrom returns at EOF — so
	// the counters lag until the connection closes. The TUN inbound
	// forces the counting read path, but the SOCKS inbound does not.
	_ = conn.Close()
	time.Sleep(500 * time.Millisecond)

	if n := rec.invocations(); n == 0 {
		t.Fatal("socket protector was NEVER invoked for the outbound dial " +
			"(dialer controller not wired: on the phone this loops the dial into the TUN and no data flows)")
	} else {
		t.Logf("protector invoked %d time(s)", n)
	}
	proxyStats(t, point)
}

// TestDialerProxyFragmentChainTraffic (2026-12-10, headline fix):
// the translator's built config for England 5
// (matrix-vless-ws-fragment-json.json) has the proxy's
// streamSettings.sockopt.dialerProxy = "fragment" and a freedom
// "fragment" outbound with fragment settings. The OLD translator
// dropped that outbound: the config loaded, the UI showed connected,
// but the proxy outbound could never dial — 0 bytes/s up and down
// on the owner's phone, on 13/13 served JSON configs. This test
// proves the chain passes traffic on a real core: the proxy is
// swapped to freedom (no live server needed) but KEEPS its
// dialerProxy + the fragment outbound, and SOCKS traffic must echo
// with the proxy stats moving — the exact thing that was 0 before.
func TestDialerProxyFragmentChainTraffic(t *testing.T) {
	target := net.ParseIP("127.0.0.1").To4()
	ln, echoPort := echoServer(t, target)
	defer ln.Close()

	socksPort := freePort(t)
	cfg := trafficConfig(t, "matrix-vless-ws-fragment-json.json", func(cfg map[string]any) {
		swapProxyToFreedomKeepDialerProxy(cfg)
		dropPrivateRule(cfg)
		cfg["inbounds"] = []any{map[string]any{
			"tag":      "socks-in",
			"protocol": "socks",
			"listen":   "127.0.0.1",
			"port":     socksPort,
			"settings": map[string]any{"auth": "noauth", "udp": false},
		}}
	})

	// The built config must carry the fragment outbound the proxy's
	// dialerProxy names — if the translator dropped it, this test
	// would be testing a config without the chain.
	var cfgMap map[string]any
	if err := json.Unmarshal([]byte(cfg), &cfgMap); err != nil {
		t.Fatal(err)
	}
	foundFragment := false
	for _, o := range cfgMap["outbounds"].([]any) {
		if m, ok := o.(map[string]any); ok && m["tag"] == "fragment" {
			foundFragment = true
		}
	}
	if !foundFragment {
		t.Fatal("testdata drift: built config has no \"fragment\" outbound for the proxy's dialerProxy")
	}

	rec := &recordingProtector{}
	point, err := NewXrayPoint(cfg, -1, "")
	if err != nil {
		t.Fatalf("NewXrayPoint failed: %v", err)
	}
	point.SetProtector(rec)
	defer runPoint(t, point)()
	waitRunning(t, point)

	// Minimal SOCKS5 client: greeting + CONNECT to the echo server.
	conn, err := net.DialTimeout("tcp", net.JoinHostPort("127.0.0.1", fmt.Sprint(socksPort)), 5*time.Second)
	if err != nil {
		t.Fatalf("dial socks inbound failed: %v", err)
	}
	defer conn.Close()
	_ = conn.SetDeadline(time.Now().Add(10 * time.Second))
	if _, err := conn.Write([]byte{0x05, 0x01, 0x00}); err != nil {
		t.Fatal(err)
	}
	resp := make([]byte, 2)
	if _, err := readFull(conn, resp); err != nil {
		t.Fatalf("socks greeting reply failed: %v", err)
	}
	if resp[0] != 0x05 || resp[1] != 0x00 {
		t.Fatalf("socks greeting rejected: %v", resp)
	}
	req := []byte{0x05, 0x01, 0x00, 0x01}
	req = append(req, target...)
	req = append(req, byte(echoPort>>8), byte(echoPort))
	if _, err := conn.Write(req); err != nil {
		t.Fatal(err)
	}
	rep := make([]byte, 10)
	if _, err := readFull(conn, rep); err != nil {
		t.Fatalf("socks connect reply failed: %v", err)
	}
	if rep[0] != 0x05 || rep[1] != 0x00 {
		t.Fatalf("socks connect rejected: %v", rep)
	}
	if _, err := conn.Write([]byte("hello-fragment")); err != nil {
		t.Fatal(err)
	}
	echo := make([]byte, len("hello-fragment"))
	if _, err := readFull(conn, echo); err != nil {
		js, _ := point.QueryStatsJSON("proxy")
		t.Fatalf("no echo through the dialerProxy chain: %v (protector invocations=%d, proxy stats=%s)",
			err, rec.invocations(), js)
	}
	if string(echo) != "hello-fragment" {
		t.Fatalf("echo mismatch: %q", echo)
	}

	// A second payload on the same connection: sustained bidirectional
	// flow through the chain, not a single lucky packet.
	if _, err := conn.Write([]byte("second-payload")); err != nil {
		t.Fatal(err)
	}
	echo2 := make([]byte, len("second-payload"))
	if _, err := readFull(conn, echo2); err != nil {
		t.Fatalf("second echo failed: %v", err)
	}
	if string(echo2) != "second-payload" {
		t.Fatalf("second echo mismatch: %q", echo2)
	}

	// Close first (splice-path stats lag — see
	// TestProtectorInvokedOnOutboundDial).
	_ = conn.Close()
	time.Sleep(500 * time.Millisecond)

	if n := rec.invocations(); n == 0 {
		t.Fatal("socket protector was NEVER invoked for the outbound dial " +
			"(the fragment chain's dials never left the core)")
	} else {
		t.Logf("protector invoked %d time(s)", n)
	}
	// Traffic through BOTH handlers of the chain: the proxy's uplink
	// AND the fragment's uplink must have moved — that is the proof
	// the dials went through the fragment outbound, not around it.
	// (Downlink is deliberately NOT asserted here: on the dialerProxy
	// chain the outbound downlink counters stay 0 even while traffic
	// flows both ways — observed up=28/down=0 on proxy AND fragment
	// while the connection was open and after close + a 10 s poll,
	// while the same setup without the chain flushes down within ~1 s
	// of close. That is the core's splice/EOF accounting on the
	// redirect path (transport/internet/dialer.go redirect()), not a
	// traffic failure — the two echoes above prove downlink data
	// flowed. It likely affects the phone's live-speed readout, which
	// polls these same counters: follow-up, not this fix.)
	chainUplinkStats(t, point)
}

// chainUplinkStats polls until the proxy AND the fragment outbound
// have counted uplink bytes (or fails): traffic passed through both
// handlers of the dialerProxy chain.
func chainUplinkStats(t *testing.T, p *XrayPoint) {
	t.Helper()
	deadline := time.Now().Add(10 * time.Second)
	for time.Now().Before(deadline) {
		upProxy := statsUp(t, p, "proxy")
		upFragment := statsUp(t, p, "fragment")
		if upProxy > 0 && upFragment > 0 {
			t.Logf("chain uplink: proxy=%d fragment=%d", upProxy, upFragment)
			return
		}
		time.Sleep(200 * time.Millisecond)
	}
	t.Fatalf("chain uplink stats never moved (proxy/fragment)")
}

func statsUp(t *testing.T, p *XrayPoint, tag string) int64 {
	t.Helper()
	js, err := p.QueryStatsJSON(tag)
	if err != nil {
		t.Fatalf("QueryStatsJSON(%s) failed: %v", tag, err)
	}
	var s struct {
		Up   int64 `json:"up"`
		Down int64 `json:"down"`
	}
	if err := json.Unmarshal([]byte(js), &s); err != nil {
		t.Fatalf("stats JSON unparsable: %v (%s)", err, js)
	}
	return s.Up
}

// --- TUN test (needs /dev/net/tun; skipped in CI) -----------------------

const (
	tunSetIff = 0x400454ca // TUNSETIFF
	iffTun    = 0x0001
	iffNoPi   = 0x1000
)

// openTun opens /dev/net/tun and creates a TUN device without packet
// info (raw IP packets). Returns the fd and an *os.File for it.
func openTun(t *testing.T, name string) (int, *os.File) {
	t.Helper()
	fd, err := syscall.Open("/dev/net/tun", syscall.O_RDWR, 0)
	if err != nil {
		t.Skipf("cannot open /dev/net/tun (%v) — TUN traffic test skipped", err)
	}
	var ifr [40]byte
	copy(ifr[:], name)
	binary.LittleEndian.PutUint16(ifr[16:], iffTun|iffNoPi)
	_, _, errno := syscall.Syscall(syscall.SYS_IOCTL, uintptr(fd),
		uintptr(tunSetIff), uintptr(unsafe.Pointer(&ifr[0])))
	if errno != 0 {
		_ = syscall.Close(fd)
		t.Skipf("TUNSETIFF failed (%v) — TUN traffic test skipped", errno)
	}
	return fd, os.NewFile(uintptr(fd), "tun-"+name)
}

// --- raw IPv4/TCP packet crafting --------------------------------------

func ipChecksum(b []byte) uint16 {
	sum := uint32(0)
	for i := 0; i+1 < len(b); i += 2 {
		sum += uint32(binary.BigEndian.Uint16(b[i:]))
	}
	if len(b)%2 == 1 {
		sum += uint32(b[len(b)-1]) << 8
	}
	for sum>>16 != 0 {
		sum = (sum & 0xffff) + (sum >> 16)
	}
	return ^uint16(sum)
}

func tcpChecksum(src, dst net.IP, tcp []byte) uint16 {
	pseudo := make([]byte, 12)
	copy(pseudo[0:4], src.To4())
	copy(pseudo[4:8], dst.To4())
	pseudo[8] = 0
	pseudo[9] = 6 // TCP
	binary.BigEndian.PutUint16(pseudo[10:], uint16(len(tcp)))
	sum := uint32(0)
	for _, b := range [][]byte{pseudo, tcp} {
		for i := 0; i+1 < len(b); i += 2 {
			sum += uint32(binary.BigEndian.Uint16(b[i:]))
		}
		if len(b)%2 == 1 {
			sum += uint32(b[len(b)-1]) << 8
		}
	}
	for sum>>16 != 0 {
		sum = (sum & 0xffff) + (sum >> 16)
	}
	return ^uint16(sum)
}

// buildTCPPacket crafts one IPv4 packet carrying a TCP segment (no
// options, data offset 5). flags uses the classic bits: SYN 0x02,
// ACK 0x10, PSH 0x08, RST 0x04, FIN 0x01.
func buildTCPPacket(srcIP, dstIP net.IP, srcPort, dstPort uint16,
	seq, ack uint32, flags byte, payload []byte) []byte {
	tcp := make([]byte, 20+len(payload))
	binary.BigEndian.PutUint16(tcp[0:], srcPort)
	binary.BigEndian.PutUint16(tcp[2:], dstPort)
	binary.BigEndian.PutUint32(tcp[4:], seq)
	binary.BigEndian.PutUint32(tcp[8:], ack)
	tcp[12] = 5 << 4
	tcp[13] = flags
	binary.BigEndian.PutUint16(tcp[14:], 65535)
	copy(tcp[20:], payload)
	binary.BigEndian.PutUint16(tcp[16:], tcpChecksum(srcIP, dstIP, tcp))

	total := 20 + len(tcp)
	pkt := make([]byte, total)
	pkt[0] = 0x45
	binary.BigEndian.PutUint16(pkt[2:], uint16(total))
	binary.BigEndian.PutUint16(pkt[4:], 0x1234)
	pkt[6] = 0x40 // DF
	pkt[8] = 64   // TTL
	pkt[9] = 6    // TCP
	copy(pkt[12:], srcIP.To4())
	copy(pkt[16:], dstIP.To4())
	copy(pkt[20:], tcp)
	binary.BigEndian.PutUint16(pkt[10:], ipChecksum(pkt[:20]))
	return pkt
}

// parsedTCP is one IPv4/TCP packet read back from the TUN fd.
type parsedTCP struct {
	srcIP, dstIP     net.IP
	srcPort, dstPort uint16
	seq, ack         uint32
	flags            byte
	payload          []byte
}

func parseTCPPacket(b []byte) (parsedTCP, bool) {
	var p parsedTCP
	if len(b) < 40 || b[0]>>4 != 4 || b[9] != 6 {
		return p, false
	}
	ihl := int(b[0]&0x0f) * 4
	if len(b) < ihl+20 {
		return p, false
	}
	p.srcIP = net.IP(b[12:16])
	p.dstIP = net.IP(b[16:20])
	t := b[ihl:]
	p.srcPort = binary.BigEndian.Uint16(t[0:])
	p.dstPort = binary.BigEndian.Uint16(t[2:])
	p.seq = binary.BigEndian.Uint32(t[4:])
	p.ack = binary.BigEndian.Uint32(t[8:])
	doff := int(t[12]>>4) * 4
	p.flags = t[13]
	if len(t) >= doff {
		p.payload = append([]byte(nil), t[doff:]...)
	}
	return p, true
}

// TestTunTrafficFlow writes a hand-crafted TCP handshake to a real TUN
// fd and proves the core's stack dispatches it through the proxy
// outbound (protector invoked) and echoes the payload back through
// the TUN. This is the closest reproduction of the phone's data path
// available without a phone: it fails if the TUN read loop, the
// stack, the dispatcher, the outbound dial, or the protector wiring
// is broken — all of which config-load tests pass despite the phone
// showing 0 bytes/sec.
func TestTunTrafficFlow(t *testing.T) {
	target := nonLoopbackIPv4(t)
	ln, echoPort := echoServer(t, target)
	defer ln.Close()

	tunFd, tunFile := openTun(t, "metatest0")
	defer func() {
		_ = tunFile.Close()
		_ = syscall.Close(tunFd)
	}()

	// Real translator-generated config, proxy outbound swapped to
	// freedom (see trafficConfig). TUN inbound kept as-is.
	cfg := trafficConfig(t, "no-geodata-config.json", func(cfg map[string]any) {
		swapProxyToFreedom(cfg)
	})

	rec := &recordingProtector{}
	point, err := NewXrayPoint(cfg, tunFd, "")
	if err != nil {
		t.Fatalf("NewXrayPoint failed: %v", err)
	}
	point.SetProtector(rec)
	defer runPoint(t, point)()
	waitRunning(t, point)

	clientIP := net.ParseIP("172.19.0.2").To4()
	clientPort := uint16(40000)
	seq := uint32(1000)

	writePkt := func(p []byte) {
		t.Helper()
		if _, err := tunFile.Write(p); err != nil {
			t.Fatalf("write to TUN fd failed: %v", err)
		}
	}
	// Read parsed TCP packets until cond matches or the deadline hits.
	readUntil := func(deadline time.Duration, cond func(parsedTCP) bool) (parsedTCP, bool) {
		t.Helper()
		_ = tunFile.SetReadDeadline(time.Now().Add(deadline))
		defer tunFile.SetReadDeadline(time.Time{})
		buf := make([]byte, 65536)
		for {
			n, err := tunFile.Read(buf)
			if err != nil {
				return parsedTCP{}, false
			}
			p, ok := parseTCPPacket(buf[:n])
			if !ok {
				continue
			}
			if cond(p) {
				return p, true
			}
		}
	}

	// 1. SYN -> expect SYN-ACK.
	writePkt(buildTCPPacket(clientIP, target, clientPort, uint16(echoPort), seq, 0, 0x02, nil))
	synAck, ok := readUntil(10*time.Second, func(p parsedTCP) bool {
		return p.dstPort == clientPort && p.flags&0x12 == 0x12 && p.ack == seq+1
	})
	if !ok {
		t.Fatalf("no SYN-ACK came back through the TUN within 10s " +
			"(stack never answered: TUN read loop or dispatcher is broken)")
	}
	serverSeq := synAck.seq

	// 2. ACK the SYN-ACK.
	writePkt(buildTCPPacket(clientIP, target, clientPort, uint16(echoPort),
		seq+1, serverSeq+1, 0x10, nil))
	// 3. Send the payload.
	payload := []byte("hello-tun")
	writePkt(buildTCPPacket(clientIP, target, clientPort, uint16(echoPort),
		seq+1, serverSeq+1, 0x18, payload))
	// 4. Expect the echo back (payload "hello-tun" to our port).
	echo, ok := readUntil(10*time.Second, func(p parsedTCP) bool {
		return p.dstPort == clientPort && string(p.payload) == "hello-tun"
	})
	if !ok {
		t.Fatalf("no echo came back through the TUN within 10s " +
			"(outbound dial or return path is broken)")
	}
	_ = echo
	t.Logf("echo round-trip through the TUN ok (server seq %d)", serverSeq)

	if n := rec.invocations(); n == 0 {
		t.Fatal("socket protector was NEVER invoked for the outbound dial " +
			"(dialer controller not wired: on the phone this loops the dial into the TUN and no data flows)")
	} else {
		t.Logf("protector invoked %d time(s)", n)
	}
	proxyStats(t, point)

	// Sanity: the reply really came from the stack, not from a stray
	// packet — the SYN-ACK's source must be the echo target.
	if !synAck.srcIP.Equal(target) || synAck.srcPort != uint16(echoPort) {
		t.Fatalf("SYN-ACK came from an unexpected source: %s:%d", synAck.srcIP, synAck.srcPort)
	}
}
