// Package xraymobile is the gomobile-bindable wrapper around Xray-core
// for the Meta VPN Android app.
//
// It exposes a minimal, Java-friendly API (see README.md): create a point
// from an Xray JSON config + the VpnService TUN fd + a geodata asset
// directory, run it, query per-outbound traffic counters, stop it.
//
// How the TUN fd and the geodata path reach the core (verified against
// Xray-core v26.11.9 source - there is NO JSON field and NO SetAssetPath
// function for either):
//
//   - TUN fd: env flag "xray.tun.fd" (platform.TunFdKey,
//     common/platform/platform.go:27), read when the tun inbound handler
//     is created (proxy/tun/tun_android.go:25, android build tag). The
//     wrapper sets it with os.Setenv before core.New, and the Android
//     tun implementation dups the fd (F_DUPFD_CLOEXEC) and sets it
//     non-blocking, so the Java side keeps ownership of its fd.
//   - Geodata: env flag "xray.location.asset" (platform.AssetLocation,
//     common/platform/platform.go:13), read by GetAssetLocation
//     (common/platform/others.go:15-17) whenever geoip.dat / geosite.dat
//     is loaded. The wrapper sets it with os.Setenv before core.New.
//
// Socket protection (outbound sockets must bypass the TUN, or dials loop
// back into the tunnel): internet.RegisterDialerController
// (transport/internet/system_dialer.go:217) - the wrapper registers ONE
// controller closure that dispatches to the currently-set SocketProtector.
// The controller runs inside net.Dialer.Control, i.e. on the outbound
// socket's fd, exactly like v2rayNG's protect() wiring.
package xraymobile

import (
	"errors"
	"fmt"
	"log"
	"os"
	"strconv"
	"strings"
	"sync"
	"syscall"

	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/stats"
	"github.com/xtls/xray-core/infra/conf/serial"
	"github.com/xtls/xray-core/transport/internet"

	// Feature registration (blank imports — init only): core.New
	// creates inbound/outbound handlers through app/proxyman/inbound
	// and app/proxyman/outbound, whose config creators are registered
	// in their init() functions. Nothing else in this package's import
	// graph imports them (in xray-core only main/distro/all does), so
	// without these two imports core.New fails with
	// "*proxyman.InboundConfig is not registered" right after the
	// router is built — the fourth consecutive phone failure, caught
	// here by the core.New tests before it ever reached the phone.
	// The proxy protocol packages (tun, vmess, vless, trojan,
	// shadowsocks, freedom, blackhole, dns) and the app features
	// (router, dns, stats, policy, dispatcher, geodata) are already
	// pulled in transitively via infra/conf.
	_ "github.com/xtls/xray-core/app/proxyman/inbound"
	_ "github.com/xtls/xray-core/app/proxyman/outbound"
)

// Version returns the bundled Xray-core version, e.g. "26.11.9".
func Version() string {
	return core.Version()
}

// SocketProtector is implemented on the Java side (VpnService.protect).
// Protect must return true when the fd was protected (routed outside the
// TUN); returning false fails the dial that owns the socket.
type SocketProtector interface {
	Protect(fd int) bool
}

// XrayPoint is one running Xray-core instance bound to one TUN fd.
type XrayPoint struct {
	mu sync.Mutex

	configJSON string
	tunFd      int
	assetPath  string

	// protector is the current socket protector (may be nil). It is
	// consulted by the single dialer controller registered in
	// SetProtector; swapping it never re-registers the controller, so
	// the process-global controller list does not grow.
	protector           SocketProtector
	controllerInstalled bool
	// protectorErr is the RegisterDialerController error, if any.
	protectorErr error

	instance *core.Instance
	running  bool
	startErr error

	// stopCh is closed by StopLoop; RunLoop returns once it is closed.
	stopCh     chan struct{}
	stopClosed bool
}

// NewXrayPoint validates the Xray JSON config and stores everything
// RunLoop needs. It does NOT start the core and does NOT touch the TUN
// fd: the fd is only consumed in RunLoop, after the Java side has
// established the TUN and detached the fd - so a bad config fails here,
// before any TUN exists. A bad TUN fd surfaces later, as a RunLoop error.
//
// configJson must be a complete Xray config (inbounds incl. the tun
// inbound, outbounds, routing, dns, stats, policy). assetPath is the
// directory holding geoip.dat / geosite.dat (may be "" when the config
// needs no geodata - the direct-ir rules then fall back to the .ir
// suffix rule the translator emits).
func NewXrayPoint(configJson string, tunFd int, assetPath string) (*XrayPoint, error) {
	if strings.TrimSpace(configJson) == "" {
		return nil, errors.New("xraymobile: empty config")
	}
	// The geodata asset location MUST be set before this validation
	// load: LoadJSONConfig builds the DNS configuration (and the
	// router) eagerly, so a config with a geosite:/geoip: rule opens
	// geosite.dat / geoip.dat right here. Before this fix the env
	// var was only set in RunLoop, so the validation load used the
	// default asset location — on Android the executable's directory
	// (/system/bin) — and every connect failed on the owner's phone
	// with "failed to open geosite.dat > stat /system/bin/geosite.dat:
	// no such file or directory" as soon as the files were cached.
	// Setting it here is safe: the env var is only read when a config
	// is built/loaded, and RunLoop sets it again before core.New.
	if assetPath != "" {
		if err := os.Setenv("xray.location.asset", assetPath); err != nil {
			return nil, fmt.Errorf("xraymobile: cannot set asset path env: %w", err)
		}
	}
	// Parse + build the config now so a malformed config (bad JSON,
	// unknown protocol, missing proxy outbound, bad tun settings) fails
	// here, before the TUN is established. LoadJSONConfig runs the full
	// infra/conf builders; core.New is deliberately NOT called here -
	// creating the instance would create the tun handler, which reads
	// the (not yet existing) TUN fd from the environment.
	if _, err := serial.LoadJSONConfig(strings.NewReader(configJson)); err != nil {
		return nil, fmt.Errorf("xraymobile: invalid config: %w", err)
	}
	return &XrayPoint{
		configJSON: configJson,
		tunFd:      tunFd,
		assetPath:  assetPath,
		stopCh:     make(chan struct{}),
	}, nil
}

// SetProtector installs the socket protector used for outbound dials.
// It registers a single process-global dialer controller (the first
// time it is called) whose closure dispatches to the protector set most
// recently, so calling SetProtector again - e.g. after a live reload
// creates a new point - does not accumulate controllers. If no
// protector is ever set, outbound sockets are NOT protected and the app
// must rely on its addDisallowedApplication exclusion instead.
//
// A failed registration is NOT silent: the error is kept on the point
// (see GetProtectorError) and logged - an unregistered controller
// means outbound dials loop back into the TUN and no data flows, the
// exact symptom the owner's phone showed, and it must never fail
// without a trace again.
func (p *XrayPoint) SetProtector(protector SocketProtector) {
	p.mu.Lock()
	p.protector = protector
	install := !p.controllerInstalled
	p.controllerInstalled = true
	p.mu.Unlock()

	if !install {
		return
	}
	// The closure reads the current protector under the mutex on every
	// dial, so a later SetProtector takes effect for later dials.
	err := internet.RegisterDialerController(func(network, address string, c syscall.RawConn) error {
		p.mu.Lock()
		protector := p.protector
		p.mu.Unlock()
		if protector == nil {
			return nil
		}
		var protectErr error
		ctrlErr := c.Control(func(fd uintptr) {
			if !protector.Protect(int(fd)) {
				protectErr = fmt.Errorf("xraymobile: SocketProtector refused fd %d (%s %s)", fd, network, address)
			}
		})
		if ctrlErr != nil {
			return ctrlErr
		}
		return protectErr
	})
	p.mu.Lock()
	p.protectorErr = err
	p.mu.Unlock()
	if err != nil {
		log.Printf("xraymobile: RegisterDialerController failed: %v", err)
	}
}

// GetProtectorError reports the socket-protector registration error, or
// "" when the controller is installed (or SetProtector was never
// called). The Java side logs a non-empty value on connect.
func (p *XrayPoint) GetProtectorError() string {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.protectorErr == nil {
		return ""
	}
	return p.protectorErr.Error()
}

// RunLoop starts the Xray instance and blocks until StopLoop is called.
// It returns nil on a clean stop, or the start error when the core
// could not start (bad TUN fd, inbound/outbound failure). The caller
// (MetaVpnService) treats a non-nil return while connected as an
// unexpected death for kill-switch purposes.
//
// RunLoop may only be called once per point; a second call returns an
// error immediately.
func (p *XrayPoint) RunLoop() error {
	p.mu.Lock()
	if p.instance != nil || p.running {
		p.mu.Unlock()
		return errors.New("xraymobile: RunLoop already called on this point")
	}
	// The TUN fd and the geodata path reach the core through the
	// environment (see the package doc). Set them immediately before
	// core.New: the tun handler reads the fd while the instance is
	// being created, and the geodata files are resolved on first use.
	if err := os.Setenv("xray.tun.fd", strconv.Itoa(p.tunFd)); err != nil {
		p.mu.Unlock()
		return fmt.Errorf("xraymobile: cannot set tun fd env: %w", err)
	}
	if p.assetPath != "" {
		if err := os.Setenv("xray.location.asset", p.assetPath); err != nil {
			p.mu.Unlock()
			return fmt.Errorf("xraymobile: cannot set asset path env: %w", err)
		}
	}
	cfg, err := serial.LoadJSONConfig(strings.NewReader(p.configJSON))
	if err != nil {
		p.mu.Unlock()
		return fmt.Errorf("xraymobile: invalid config: %w", err)
	}
	instance, err := core.New(cfg)
	if err != nil {
		p.mu.Unlock()
		return fmt.Errorf("xraymobile: cannot create instance: %w", err)
	}
	p.instance = instance
	p.mu.Unlock()

	if err := instance.Start(); err != nil {
		p.mu.Lock()
		p.startErr = err
		p.mu.Unlock()
		_ = instance.Close()
		return fmt.Errorf("xraymobile: cannot start instance: %w", err)
	}

	p.mu.Lock()
	p.running = true
	stopCh := p.stopCh
	p.mu.Unlock()

	// Block until StopLoop closes the channel. The instance itself has
	// no death callback; an unexpected core death is detected by the
	// Java side (stats polling failures), per the service design.
	<-stopCh

	p.mu.Lock()
	p.running = false
	p.mu.Unlock()
	if err := instance.Close(); err != nil {
		return fmt.Errorf("xraymobile: error closing instance: %w", err)
	}
	return nil
}

// StopLoop stops a running point (or a point whose RunLoop has not
// started yet - RunLoop then returns immediately). It is idempotent:
// calling it twice returns nil the second time.
func (p *XrayPoint) StopLoop() error {
	p.mu.Lock()
	defer p.mu.Unlock()
	if p.stopClosed {
		return nil
	}
	p.stopClosed = true
	close(p.stopCh)
	return nil
}

// GetIsRunning reports whether the instance is started and not yet stopped.
func (p *XrayPoint) GetIsRunning() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.running
}

// QueryStatsJSON returns the cumulative traffic counters for one
// outbound tag as {"up":<bytes>,"down":<bytes>}. "up" is bytes the app
// sent through the outbound, "down" bytes received. Counters are the
// stats-manager counters "outbound>>><tag>>>>traffic>>>uplink" /
// "...>>>downlink" (app/proxyman/outbound/handler.go), which only exist
// when the config enables them (stats:{} + policy system
// statsOutboundUplink/Downlink - see ConfigTranslator). A missing
// counter reads as 0. Returns an error when the instance was never
// started.
func (p *XrayPoint) QueryStatsJSON(tag string) (string, error) {
	p.mu.Lock()
	instance := p.instance
	running := p.running
	p.mu.Unlock()
	if instance == nil || !running {
		return "", errors.New("xraymobile: instance is not running")
	}
	manager := instance.GetFeature(stats.ManagerType())
	if manager == nil {
		return "", errors.New("xraymobile: no stats manager feature")
	}
	statsManager, ok := manager.(stats.Manager)
	if !ok {
		return "", errors.New("xraymobile: stats feature is not a stats manager")
	}
	var up, down int64
	if c := statsManager.GetCounter("outbound>>>" + tag + ">>>traffic>>>uplink"); c != nil {
		up = c.Value()
	}
	if c := statsManager.GetCounter("outbound>>>" + tag + ">>>traffic>>>downlink"); c != nil {
		down = c.Value()
	}
	return fmt.Sprintf("{\"up\":%d,\"down\":%d}", up, down), nil
}
