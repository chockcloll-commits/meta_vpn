module metavpn/xraymobile

go 1.27

require github.com/xtls/xray-core v1.260327.1-0.20260627131803-45cf2898ab12

require (
	github.com/andybalholm/brotli v1.0.6 // indirect
	github.com/apernet/quic-go v0.59.1-0.20260425001925-6c6cc9bcb716 // indirect
	github.com/cloudflare/circl v1.6.4 // indirect
	github.com/ghodss/yaml v1.0.1-0.20220118164431-d8423dcdf344 // indirect
	github.com/google/btree v1.1.2 // indirect
	github.com/gorilla/websocket v1.5.3 // indirect
	github.com/juju/ratelimit v1.0.2 // indirect
	github.com/klauspost/compress v1.20.1 // indirect
	github.com/klauspost/cpuid/v2 v2.3.0 // indirect
	github.com/miekg/dns v1.1.72 // indirect
	github.com/pelletier/go-toml v1.9.5 // indirect
	github.com/pion/dtls/v3 v3.1.5 // indirect
	github.com/pion/logging v0.2.4 // indirect
	github.com/pion/stun/v3 v3.1.6 // indirect
	github.com/pion/transport/v4 v4.1.0 // indirect
	github.com/pires/go-proxyproto v0.12.0 // indirect
	github.com/quic-go/qpack v0.6.0 // indirect
	github.com/refraction-networking/utls v1.8.3-0.20260301010127-aa6edf4b11af // indirect
	github.com/robfig/cron/v3 v3.0.1 // indirect
	github.com/sagernet/sing v0.5.1 // indirect
	github.com/sagernet/sing-shadowsocks v0.2.7 // indirect
	github.com/vishvananda/netlink v1.3.1 // indirect
	github.com/vishvananda/netns v0.0.5 // indirect
	github.com/wlynxg/anet v0.0.5 // indirect
	github.com/xtls/reality v0.0.0-20260322125925-9234c772ba8f // indirect
	go4.org/netipx v0.0.0-20231129151722-fdeea329fbba // indirect
	golang.org/x/crypto v0.59.0 // indirect
	golang.org/x/exp v0.0.0-20240506185415-9bf2ced13842 // indirect
	golang.org/x/mobile v0.0.0-20261202152028-1141fba19917 // indirect
	golang.org/x/mod v0.43.0 // indirect
	golang.org/x/net v0.63.0 // indirect
	golang.org/x/sync v0.25.0 // indirect
	golang.org/x/sys v0.50.0 // indirect
	golang.org/x/text v0.44.0 // indirect
	golang.org/x/time v0.14.0 // indirect
	golang.org/x/tools v0.53.0 // indirect
	golang.zx2c4.com/wintun v0.0.0-20230126152724-0fa3db229ce2 // indirect
	golang.zx2c4.com/wireguard v0.0.0-20250521234502-f333402bd9cb // indirect
	golang.zx2c4.com/wireguard/windows v1.0.1 // indirect
	google.golang.org/genproto/googleapis/rpc v0.0.0-20260817212433-ac3dfec99bb1 // indirect
	google.golang.org/grpc v1.81.1 // indirect
	google.golang.org/protobuf v1.36.11 // indirect
	gopkg.in/yaml.v2 v2.4.0 // indirect
	gvisor.dev/gvisor v0.0.0-20260122175437-89a5d21be8f0 // indirect
	lukechampine.com/blake3 v1.4.1 // indirect
)

// Pinned Xray-core: release tag v26.6.27 (commit 45cf2898ab12e97a55dd8f1f3d78d903340bdc9e,
// 2026-06-27) — PINNED HERE DELIBERATELY, not the latest v26.11.9.
// Upstream added validateOutboundTransportSecurity in v26.7.11 (verified
// in source: absent in v26.6.27, present in v26.7.11 / v26.9.30 /
// v26.11.9): it rejects VLESS/Trojan without TLS or other encryption to
// a public address at config-build time, and no translator-side emission
// can satisfy it without inventing security the server does not have.
// The panel serves plain VLESS servers (10 of 65 served links), so the
// last release without the check is what makes them load. Trade-off:
// v26.6.27 predates upstream's removal of three compromised root CAs
// (v26.10.21) and the default MPTCP disable (v26.10.31); the MPTCP one
// does not apply to this app (no listening sockets, no socks/http
// inbound). Follow-up: when a fork of xray-core with only that check
// removed exists, switch to a replace to the fork at v26.11.9+ and
// re-pin here. Until then DO NOT "upgrade" this pin past v26.6.27 —
// every later release rejects plain VLESS and the owner's phone fails
// with "vless without TLS or other encryption is prohibited...".
// The tag itself is NOT usable as a Go module version: xray-core's
// go.mod declares module github.com/xtls/xray-core with no /v26 suffix,
// so a v26.x.y version would require the import path
// .../xray-core/v26. The pseudo-version above is the v26.6.27 commit on
// top of the latest v1.* tag (v1.260327.0, 2026-03-27).
// To upgrade: pick the new release tag, take its commit + commit date,
// and form v1.<last-v1-tag-patch+1>-0.<YYYYMMDDHHMMSS>-<commit12>.

tool golang.org/x/mobile/cmd/gomobile

tool golang.org/x/mobile/cmd/gobind
