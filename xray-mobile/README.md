# xray-mobile — gomobile wrapper around Xray-core

The Meta VPN Android app's tunnel core. A thin Go wrapper that the app
binds into an AAR with `gomobile bind` and calls from
`MetaVpnService.java` via the generated `com.meta.vpn.xray.xraymobile` package (gobind appends the Go package name `xraymobile` to `-javapkg com.meta.vpn.xray`).

## Pinned version

**Xray-core v26.6.27** — release tag `v26.6.27`, commit
`45cf2898ab12e97a55dd8f1f3d78d903340bdc9e` (2026-06-27). PINNED HERE
DELIBERATELY, not the latest v26.11.9: upstream added
`validateOutboundTransportSecurity` in v26.7.11 (verified in source:
absent in v26.6.27, present in v26.7.11 / v26.9.30 / v26.11.9) — it
rejects VLESS/Trojan without TLS or other encryption to a public
address at config-build time, and no translator-side emission can
satisfy it without inventing security the server does not have. The
panel serves plain VLESS servers (10 of 65 served links), so the last
release without the check is what makes them load. Trade-off: v26.6.27
predates upstream's removal of three compromised root CAs (v26.10.21)
and the default MPTCP disable (v26.10.31, which does not apply here —
no listening sockets). Follow-up: when a fork of xray-core with only
that check removed exists, switch to a `replace` to the fork at
v26.11.9+ and re-pin. Until then DO NOT "upgrade" this pin past
v26.6.27.

Go-module caveat: the `v26.6.27` tag itself is NOT consumable as a Go
module version — xray-core's `go.mod` declares
`module github.com/xtls/xray-core` with no `/v26` suffix, so a
`v26.x.y` version would require the import path
`.../xray-core/v26`. The `go.mod` therefore requires the
pseudo-version of the v26.6.27 commit on top of the latest `v1.*` tag
(`v1.260327.0`, 2026-03-27):

```
github.com/xtls/xray-core v1.260327.1-0.20260627131803-45cf2898ab12
```

To upgrade: take the new release tag's commit hash + commit date and
form `v1.<last-v1-tag-patch+1>-0.<YYYYMMDDHHMMSS>-<first-12-of-hash>`.

Xray-core v26.6.27 needs **Go >= 1.27** (`go 1.27` in its go.mod);
CI must install Go from this module's `go.mod` (setup-go
`go-version-file`), as the previous core's CI job did.

License note: Xray-core is **MPL-2.0**; the app's LICENSE/NOTICE
carry the Xray-core attribution.

## Build (CI)

`golang.org/x/mobile` is a tool dependency of this module. CI
installs both tools first — `gomobile bind` execs `gobind` from PATH
and fails with "gobind was not found" if only `go run gomobile` is
used:

```
cd xray-mobile
go install golang.org/x/mobile/cmd/gomobile golang.org/x/mobile/cmd/gobind
export PATH="$PATH:$(go env GOPATH)/bin"
gomobile init
gomobile bind -target android/arm,android/arm64 -androidapi 23 \
  -javapkg com.meta.vpn.xray \
  -ldflags "-checklinkname=0 -s -w -extldflags=-Wl,-z,max-page-size=16384" \
  -o xray.aar metavpn/xraymobile
```

(Upstream gomobile names the native lib `libgojni.so` in the AAR — there is no `-libname` flag upstream; the sagernet fork added it. The `-target android/arm,android/arm64` ships arm64-v8a +
armeabi-v7a only — every real phone, one universal APK; x86/x86_64
emulator code is dropped. `-s -w` strips Go symbols/DWARF from the
.so. The `-extldflags -Wl,-z,max-page-size=16384` forces 16 KB page
size — the NDK r28 default is 4 KB for the 32-bit armeabi-v7a .so,
which would fail the 16 KB alignment gate, target SDK 35 / Android
15. `-checklinkname=0` is REQUIRED: Xray-core's dependency
wlynxg/anet linknames the stdlib symbol `net.zoneCache`, which the
linker rejects without it — proven by a local bind failure
(`link: github.com/wlynxg/anet: invalid reference to net.zoneCache`).)

The AAR is downloaded into `android/app/libs/` as `xray.aar` (never
committed) and the app depends on it with
`implementation files('libs/xray.aar')`.

## API contract (frozen — do not change signatures silently)

```go
func NewXrayPoint(configJson string, tunFd int, assetPath string) (*XrayPoint, error)
func (p *XrayPoint) RunLoop() error
func (p *XrayPoint) StopLoop() error
func (p *XrayPoint) GetIsRunning() bool
func (p *XrayPoint) QueryStatsJSON(tag string) (string, error)
func Version() string

type SocketProtector interface { Protect(fd int) bool }
func (p *XrayPoint) SetProtector(protector SocketProtector)
```

- `NewXrayPoint` parses + builds the config (fails fast on a bad
  config, before any TUN exists) but does NOT start the core and does
  NOT touch the fd. `tunFd` is the detached fd from
  `VpnService.Builder.establish()`; `assetPath` is the directory
  holding `geoip.dat` / `geosite.dat` ("" when the config needs no
  geodata).
- `RunLoop` starts the instance and blocks until `StopLoop` is called;
  it returns nil on a clean stop, or the start error (bad TUN fd,
  inbound/outbound failure). The Java side treats a non-nil return
  while connected as an unexpected death (kill-switch input).
- `QueryStatsJSON(tag)` returns `{"up":<bytes>,"down":<bytes>}` —
  cumulative bytes through the outbound tagged `tag`, from the
  stats-manager counters `outbound>>><tag>>>>traffic>>>uplink` /
  `>>>downlink`. A missing counter reads as 0; an error is returned
  when the instance is not running. Requires the config to enable the
  counters (`stats:{}` + policy system `statsOutboundUplink` /
  `statsOutboundDownlink` — see ConfigTranslator).
- `Version()` returns the Xray-core version string, e.g. `"26.11.9"`.
- `SetProtector` wires outbound-socket protection: the first call
  registers one process-global dialer controller
  (`internet.RegisterDialerController`); its closure dispatches to the
  protector set most recently, so re-setting it never accumulates
  controllers. A `Protect` returning false fails the dial. If no
  protector is ever set, outbound sockets are NOT protected and the app
  relies on its `addDisallowedApplication` exclusion instead.

## How the TUN fd and geodata reach the core

There is NO JSON config field for the TUN fd and NO `SetAssetPath`
function in Xray-core v26.11.9 — both travel through process
environment variables, the same mechanism v2rayNG uses:

- TUN fd: env `xray.tun.fd` (`platform.TunFdKey`,
  `common/platform/platform.go:27`), read when the tun inbound
  handler is created (`proxy/tun/tun_android.go:25`). The wrapper sets
  it with `os.Setenv` immediately before `core.New` in `RunLoop`
  (the handler is created during `core.New`, and the Android
  implementation dups the fd with `F_DUPFD_CLOEXEC`, so Java keeps
  ownership of its fd). The tun inbound JSON itself carries no
  address/stack fields — the TUN interface address (172.19.0.1/30)
  is assigned by Android's `VpnService.Builder`, not by Xray; the
  gvisor packet stack is internal to Xray's tun handler.
- Geodata: env `xray.location.asset` (`platform.AssetLocation`,
  `common/platform/platform.go:13`), read by `GetAssetLocation`
  (`common/platform/others.go:15-17`) whenever `geoip.dat` /
  `geosite.dat` is loaded. The wrapper sets it with `os.Setenv`
  before `core.New` in `RunLoop`.

Env vars are process-global: with one point alive at a time (the
app's design) this is safe; a second point overwrites them when its
`RunLoop` starts, which is exactly when its own fd matters.

## Local verification

```
go vet ./...    # host target (Go >= 1.27 toolchain)
go build ./...  # host target; the Android AAR is built in CI only
```

`gomobile bind` for Android needs the Android SDK + NDK and is the
CI gate; it cannot run on this VM (no SDK/NDK for the bind step,
same as the previous core's build).
