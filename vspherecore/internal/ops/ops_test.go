package ops

import (
	"context"
	"strings"
	"testing"
	"time"

	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/session"
)

func wantCode(t *testing.T, err error, code errs.Code) *errs.Error {
	t.Helper()
	if err == nil {
		t.Fatalf("expected error %s, got nil", code)
	}
	e := errs.FromError(err)
	if e.Code != code {
		t.Fatalf("code = %s, want %s (%s)", e.Code, code, e.Message)
	}
	return e
}

func TestConfirmRequired(t *testing.T) {
	ctx := context.Background()
	if _, _, err := PowerOff(ctx, nil, "vm-1", false); errs.CodeOf(err) != errs.CodeTaskFailed {
		t.Fatalf("powerOff confirm: %v", err)
	}
	if _, _, err := Reset(ctx, nil, "vm-1", false); errs.CodeOf(err) != errs.CodeTaskFailed {
		t.Fatalf("reset confirm: %v", err)
	}
	if _, _, err := ShutdownGuest(ctx, nil, "vm-1", false); errs.CodeOf(err) != errs.CodeTaskFailed {
		t.Fatalf("shutdownGuest confirm: %v", err)
	}
	if _, _, err := RebootGuest(ctx, nil, "vm-1", false); errs.CodeOf(err) != errs.CodeTaskFailed {
		t.Fatalf("rebootGuest confirm: %v", err)
	}
	if _, _, err := SnapshotCreate(ctx, nil, "vm-1", "snap", "", false, false, false); errs.CodeOf(err) != errs.CodeTaskFailed {
		t.Fatalf("snapshot.create confirm: %v", err)
	}
	if _, _, err := SnapshotRevert(ctx, nil, "vm-1", "", false); errs.CodeOf(err) != errs.CodeTaskFailed {
		t.Fatalf("snapshot.revert confirm: %v", err)
	}
	if _, _, err := SnapshotRemove(ctx, nil, "vm-1", "snapshot-1", false, false); errs.CodeOf(err) != errs.CodeTaskFailed {
		t.Fatalf("snapshot.remove confirm: %v", err)
	}
	if _, _, err := SnapshotRemoveAll(ctx, nil, "vm-1", false); errs.CodeOf(err) != errs.CodeTaskFailed {
		t.Fatalf("snapshot.removeAll confirm: %v", err)
	}
	if _, _, err := ConfigSet(ctx, nil, ConfigSetRequest{MorID: "vm-1", Confirm: false, NumCPUs: intPtr(2)}); errs.CodeOf(err) != errs.CodeTaskFailed {
		t.Fatalf("config.set confirm: %v", err)
	}
	if _, _, err := DiskAdd(ctx, nil, DiskAddRequest{MorID: "vm-1", CapacityGB: 10, Confirm: false}); errs.CodeOf(err) != errs.CodeTaskFailed {
		t.Fatalf("disk.add confirm: %v", err)
	}
	if _, _, err := DeviceRemove(ctx, nil, "vm-1", 200, false); errs.CodeOf(err) != errs.CodeTaskFailed {
		t.Fatalf("device.remove confirm: %v", err)
	}
	if _, _, err := HostOpReboot(ctx, nil, false, "test"); errs.CodeOf(err) != errs.CodeTaskFailed {
		t.Fatalf("host reboot confirm: %v", err)
	}
	if _, _, err := HostOpShutdown(ctx, nil, false); errs.CodeOf(err) != errs.CodeTaskFailed {
		t.Fatalf("host shutdown confirm: %v", err)
	}
}

func intPtr(v int) *int { return &v }

func TestConfigSetValidation(t *testing.T) {
	ctx := context.Background()
	cases := []struct {
		name string
		req  ConfigSetRequest
		code errs.Code
	}{
		{"no changes", ConfigSetRequest{MorID: "vm-1", Confirm: true}, errs.CodeInternal},
		{"numCpus low", ConfigSetRequest{MorID: "vm-1", Confirm: true, NumCPUs: intPtr(0)}, errs.CodeInternal},
		{"numCpus high", ConfigSetRequest{MorID: "vm-1", Confirm: true, NumCPUs: intPtr(1025)}, errs.CodeInternal},
		{"memory low", ConfigSetRequest{MorID: "vm-1", Confirm: true, MemoryMB: int64Ptr(0)}, errs.CodeInternal},
		{"memory high", ConfigSetRequest{MorID: "vm-1", Confirm: true, MemoryMB: int64Ptr(4194308)}, errs.CodeInternal},
		{"memory not multiple of 4", ConfigSetRequest{MorID: "vm-1", Confirm: true, MemoryMB: int64Ptr(6)}, errs.CodeInternal},
		{"reserved extra key", ConfigSetRequest{MorID: "vm-1", Confirm: true, ExtraConfig: map[string]string{"vpod.magic": "1"}}, errs.CodeInternal},
		{"empty extra key", ConfigSetRequest{MorID: "vm-1", Confirm: true, ExtraConfig: map[string]string{" ": "1"}}, errs.CodeInternal},
		{"long extra value", ConfigSetRequest{MorID: "vm-1", Confirm: true, ExtraConfig: map[string]string{"guestinfo.test": strings.Repeat("a", 1025)}}, errs.CodeInternal},
		{"empty remove key", ConfigSetRequest{MorID: "vm-1", Confirm: true, ExtraConfigRemove: []string{""}}, errs.CodeInternal},
		{"set and remove", ConfigSetRequest{MorID: "vm-1", Confirm: true, ExtraConfig: map[string]string{"guestinfo.test": "1"}, ExtraConfigRemove: []string{"guestinfo.test"}}, errs.CodeInternal},
		{"empty morId", ConfigSetRequest{MorID: "", Confirm: true, NumCPUs: intPtr(2)}, errs.CodeInternal},
	}
	for _, tc := range cases {
		_, _, err := ConfigSet(ctx, nil, tc.req)
		if errs.CodeOf(err) != tc.code {
			t.Errorf("%s: code=%s want=%s err=%v", tc.name, errs.CodeOf(err), tc.code, err)
		}
	}
}

func int64Ptr(v int64) *int64 { return &v }

func TestSnapshotNameValidation(t *testing.T) {
	ctx := context.Background()
	if _, _, err := SnapshotCreate(ctx, nil, "vm-1", "  ", "", false, false, true); errs.CodeOf(err) != errs.CodeInternal {
		t.Fatalf("empty name: %v", err)
	}
	if _, _, err := SnapshotCreate(ctx, nil, "vm-1", strings.Repeat("a", 101), "", false, false, true); errs.CodeOf(err) != errs.CodeInternal {
		t.Fatalf("long name: %v", err)
	}
	if _, _, err := SnapshotRemove(ctx, nil, "vm-1", " ", false, true); errs.CodeOf(err) != errs.CodeInternal {
		t.Fatalf("empty snapshotId: %v", err)
	}
}

func TestDiskAddValidation(t *testing.T) {
	ctx := context.Background()
	if _, _, err := DiskAdd(ctx, nil, DiskAddRequest{MorID: "vm-1", CapacityGB: 0, Confirm: true}); errs.CodeOf(err) != errs.CodeInternal {
		t.Fatalf("capacity 0: %v", err)
	}
	if _, _, err := DiskAdd(ctx, nil, DiskAddRequest{MorID: "vm-1", CapacityGB: 60001, Confirm: true}); errs.CodeOf(err) != errs.CodeInternal {
		t.Fatalf("capacity high: %v", err)
	}
}

func TestScreenshotUnsupported(t *testing.T) {
	_, _, err := Screenshot(context.Background(), &session.Session{ApiVersion: "3.5"}, "vm-1")
	e := wantCode(t, err, errs.CodeUnsupportedVersion)
	if !strings.Contains(e.Hint, "Host Client web console") {
		t.Fatalf("hint: %q", e.Hint)
	}
	if !strings.Contains(e.Message, "ESXi 4.0") {
		t.Fatalf("message: %q", e.Message)
	}
	if _, _, err := Screenshot(context.Background(), &session.Session{ApiVersion: "3.5"}, " "); errs.CodeOf(err) != errs.CodeInternal {
		t.Fatalf("empty morId must fail before version check: %v", err)
	}
	// ESXi 6.7 поддерживает CreateScreenshot_Task: гейт пропускает вызов,
	// а без подключённой сессии возвращается INTERNAL.
	if _, _, err := Screenshot(context.Background(), &session.Session{ApiVersion: "6.7.0"}, "vm-1"); errs.CodeOf(err) != errs.CodeInternal {
		t.Fatalf("6.7 must pass the version gate: %v", err)
	}
}

func TestScreenshotHelpers(t *testing.T) {
	if got := screenshotFilePath("[datastore1] vm/vm-1.png"); got != "[datastore1] vm/vm-1.png" {
		t.Fatalf("string result: %q", got)
	}
	if got := screenshotFilePath(nil); got != "" {
		t.Fatalf("nil result: %q", got)
	}
	type fakeShot struct{ ScreenShotFile string }
	if got := screenshotFilePath(&fakeShot{ScreenShotFile: " [ds] a.png "}); got != "[ds] a.png" {
		t.Fatalf("struct result: %q", got)
	}
	if got := screenshotFilePath(map[string]any{"screenShotFile": "[ds] b.png"}); got != "[ds] b.png" {
		t.Fatalf("map result: %q", got)
	}
	if got := screenshotMimeType("vm/a.jpg", nil); got != "image/jpeg" {
		t.Fatalf("mime jpg: %q", got)
	}
	if got := screenshotMimeType("vm/a.png", nil); got != "image/png" {
		t.Fatalf("mime png: %q", got)
	}
	if got := screenshotMimeType("vm/a.bin", []byte{0xFF, 0xD8, 0xFF}); got != "image/jpeg" {
		t.Fatalf("mime by signature: %q", got)
	}
	png := []byte{
		0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n',
		0, 0, 0, 13, 'I', 'H', 'D', 'R',
		0, 0, 0x02, 0x80,
		0, 0, 0x01, 0xe0,
	}
	w, h := pngDimensions(png)
	if w != 640 || h != 480 {
		t.Fatalf("png dimensions: %dx%d", w, h)
	}
	if w, h := pngDimensions([]byte("not a png")); w != 0 || h != 0 {
		t.Fatalf("non-png dimensions: %dx%d", w, h)
	}
}

func TestHostValidation(t *testing.T) {
	ctx := context.Background()
	check := func(name string, err error, code errs.Code) {
		t.Helper()
		if errs.CodeOf(err) != code {
			t.Errorf("%s: code=%s want=%s err=%v", name, errs.CodeOf(err), code, err)
		}
	}
	_, _, err := HostServiceSet(ctx, nil, "evil; rm -rf /", true)
	check("service id", err, errs.CodeInternal)
	_, _, err = HostFirewallSetRuleset(ctx, nil, "bad id", true)
	check("ruleset id", err, errs.CodeInternal)
	_, _, err = HostNetworkAddVSwitch(ctx, nil, "bad name")
	check("vswitch name", err, errs.CodeInternal)
	_, _, err = HostNetworkAddPortgroup(ctx, nil, "pg", "vSwitch0", 5000)
	check("vlan", err, errs.CodeInternal)
	_, _, err = HostNetworkSetDns(ctx, nil, "host name", "", nil)
	check("hostname", err, errs.CodeInternal)
	_, _, err = HostNetworkSetDns(ctx, nil, "", "", []string{"not-an-ip"})
	check("dns server", err, errs.CodeInternal)
	_, _, err = HostNetworkSetDns(ctx, nil, "", "", nil)
	check("dns empty", err, errs.CodeInternal)
	_, _, err = HostDatetimeSetNtp(ctx, nil, true, nil)
	check("ntp no servers", err, errs.CodeInternal)
	_, _, err = HostDatetimeSetNtp(ctx, nil, false, []string{"bad server!"})
	check("ntp server", err, errs.CodeInternal)
	_, _, err = HostAccountAdd(ctx, nil, "bad id", "Secret123!", "desc")
	check("account id", err, errs.CodeInternal)
	if strings.Contains(errs.FromError(err).Message, "Secret123!") {
		t.Fatalf("password leaked in message")
	}
	_, _, err = HostAccountAdd(ctx, nil, "vpoduser", "", "desc")
	check("empty password", err, errs.CodeInternal)
	_, _, err = HostLockdownSet(ctx, nil, "lockdownBogus")
	check("lockdown mode", err, errs.CodeInternal)
	_, _, err = HostOptionSet(ctx, nil, "bad name!", "1")
	check("option name", err, errs.CodeInternal)
	_, _, err = HostSnmpSet(ctx, nil, true, "bad target!")
	check("snmp target", err, errs.CodeInternal)
	_, _, err = HostPatchInstall(ctx, nil)
	check("patch install", err, errs.CodeNotImplemented)
	_, _, err = HostLogsTail(ctx, nil, "../../etc/passwd", 10)
	check("logs file", err, errs.CodeInternal)
}

func TestFindControllerAndUnit(t *testing.T) {
	scsi := &types.VirtualLsiLogicController{
		VirtualSCSIController: types.VirtualSCSIController{
			VirtualController: types.VirtualController{
				VirtualDevice: types.VirtualDevice{Key: 1000},
				BusNumber:     0,
			},
		},
	}
	unit0 := int32(0)
	unit7 := int32(7)
	devices := []types.BaseVirtualDevice{
		scsi,
		&types.VirtualDisk{VirtualDevice: types.VirtualDevice{Key: 2000, ControllerKey: 1000, UnitNumber: &unit0}},
		&types.VirtualDisk{VirtualDevice: types.VirtualDevice{Key: 2001, ControllerKey: 1000, UnitNumber: &unit7}},
	}
	_, key, unit, err := findControllerAndUnit(devices)
	if err != nil {
		t.Fatalf("unexpected: %v", err)
	}
	if key != 1000 || unit != 1 {
		t.Fatalf("got key=%d unit=%d, want 1000/1", key, unit)
	}
	if _, _, _, err := findControllerAndUnit(nil); errs.CodeOf(err) != errs.CodeTaskFailed {
		t.Fatalf("no controller must fail: %v", err)
	}
	ide := &types.VirtualIDEController{VirtualController: types.VirtualController{VirtualDevice: types.VirtualDevice{Key: 3000}}}
	_, key, unit, err = findControllerAndUnit([]types.BaseVirtualDevice{ide})
	if err != nil || key != 3000 || unit != 0 {
		t.Fatalf("ide fallback: key=%d unit=%d err=%v", key, unit, err)
	}
}

func TestParseDatastorePath(t *testing.T) {
	ds, rel, ok := parseDatastorePath("[datastore1] vm/vm.vmx")
	if !ok || ds != "datastore1" || rel != "vm/vm.vmx" {
		t.Fatalf("got %q %q %v", ds, rel, ok)
	}
	ds, rel, ok = parseDatastorePath("[ds with space] dir/")
	if !ok || ds != "ds with space" || rel != "dir/" {
		t.Fatalf("got %q %q %v", ds, rel, ok)
	}
	if _, _, ok := parseDatastorePath("bad"); ok {
		t.Fatalf("bad path must not parse")
	}
}

func TestBuildSnapshotNodes(t *testing.T) {
	now := time.Unix(1700000000, 0)
	nodes := buildSnapshotNodes([]types.VirtualMachineSnapshotTree{
		{
			Snapshot:    types.ManagedObjectReference{Type: "VirtualMachineSnapshot", Value: "snapshot-1"},
			Name:        "root",
			Description: "first",
			CreateTime:  now,
			State:       types.VirtualMachinePowerStatePoweredOn,
			Quiesced:    true,
			ChildSnapshotList: []types.VirtualMachineSnapshotTree{
				{
					Snapshot:   types.ManagedObjectReference{Type: "VirtualMachineSnapshot", Value: "snapshot-2"},
					Name:       "child",
					CreateTime: now.Add(time.Minute),
					State:      types.VirtualMachinePowerStatePoweredOff,
				},
			},
		},
	})
	if len(nodes) != 1 || nodes[0].ID != "snapshot-1" || nodes[0].CreateTimeMs != now.UnixMilli() || !nodes[0].Quiesced {
		t.Fatalf("bad root: %+v", nodes)
	}
	if len(nodes[0].Children) != 1 || nodes[0].Children[0].ID != "snapshot-2" || nodes[0].Children[0].Quiesced {
		t.Fatalf("bad child: %+v", nodes[0].Children)
	}
	if nodes[0].Children[0].Children == nil {
		t.Fatalf("children must be an empty array, not nil")
	}
}

func TestTaskInfoResult(t *testing.T) {
	ti := &types.TaskInfo{
		Key:      "task-1",
		State:    types.TaskInfoStateError,
		Progress: 50,
		Error: &types.LocalizedMethodFault{
			LocalizedMessage: "boom",
			Fault:            &types.RuntimeFault{},
		},
	}
	res := taskInfoResult("fallback", ti, 12)
	if res.TaskKey != "task-1" || res.State != "error" || res.Progress != 50 || res.ErrorMsg != "boom" || res.DurationMs != 12 {
		t.Fatalf("unexpected: %+v", res)
	}
	ok := taskInfoResult("task-2", &types.TaskInfo{State: types.TaskInfoStateSuccess, Progress: 100}, 5)
	if ok.State != "success" || ok.ErrorMsg != "" {
		t.Fatalf("unexpected: %+v", ok)
	}
	running := taskInfoResult("task-3", &types.TaskInfo{State: types.TaskInfoStateRunning, Progress: 10}, 3)
	if running.State != "running" {
		t.Fatalf("unexpected: %+v", running)
	}
}
