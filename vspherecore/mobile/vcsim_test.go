package mobile

import (
	"context"
	"crypto/tls"
	"testing"
	"time"

	"github.com/vmware/govmomi/simulator"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/events"
	"app.vpod.core/internal/inventory"
	"app.vpod.core/internal/ops"
	"app.vpod.core/internal/perf"
	"app.vpod.core/internal/session"
	"app.vpod.core/internal/transport"
)

// TestVCsimSessionAndOps поднимает govmomi/simulator (vcsim) с TLS и
// проверяет подключение через session.Connect, чтение инвентаря, perf,
// events и управление питанием ВМ через новый пакет ops.
func TestVCsimSessionAndOps(t *testing.T) {
	model := simulator.VPX()
	model.Datacenter = 1
	model.Host = 1
	model.Cluster = 0
	model.ClusterHost = 0
	model.Machine = 1
	model.Datastore = 1
	model.Autostart = true
	if err := model.Create(); err != nil {
		t.Skipf("vcsim is not available: %v", err)
	}
	defer model.Remove()
	model.Service.TLS = new(tls.Config)
	model.Service.RegisterEndpoints = true
	srv := model.Service.NewServer()
	defer srv.Close()

	pin := transport.Sha256Hex(srv.Certificate().Raw)
	baseURL := "https://" + srv.URL.Host + "/"
	user := "user"
	pass := "pass"
	if srv.URL.User != nil {
		user = srv.URL.User.Username()
		if p, ok := srv.URL.User.Password(); ok {
			pass = p
		}
	}
	hostID := "vcsim-test"
	mgr := session.Default()
	defer func() {
		_ = mgr.Disconnect(context.Background(), hostID)
	}()
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()

	conn, err := mgr.Connect(ctx, session.ConnectRequest{
		HostID:   hostID,
		URL:      baseURL,
		User:     user,
		Password: pass,
		TLSMode:  "tofu",
		Pin:      pin,
	})
	if err != nil {
		t.Fatalf("session.Connect to vcsim: %v", err)
	}
	if conn.HostApiVersion == "" {
		t.Fatalf("empty host API version")
	}
	s, err := mgr.Get(hostID)
	if err != nil {
		t.Fatalf("session.Get: %v", err)
	}

	about, _, err := inventory.AboutInfo(ctx, s)
	if err != nil {
		t.Fatalf("inventory.AboutInfo: %v", err)
	}
	if about.ApiVersion == "" {
		t.Fatalf("AboutInfo has empty apiVersion")
	}

	vms, _, err := inventory.VMs(ctx, s, false)
	if err != nil {
		t.Fatalf("inventory.VMs: %v", err)
	}
	if len(vms) == 0 {
		t.Fatalf("vcsim returned no VMs")
	}
	vm := vms[0]
	if vm.MorId == "" {
		t.Fatalf("VM has empty morId")
	}

	// perf.query: vcsim может поддерживать не все счётчики, поэтому
	// отсутствие данных не считается ошибкой теста.
	if counters, _, cerr := perf.Counters(ctx, s, true); cerr != nil {
		t.Logf("vcsim perf.Counters is unavailable: %v", cerr)
	} else {
		name := "cpu.usage.average"
		found := false
		for _, c := range counters.Counters {
			if c.Name == name {
				found = true
				break
			}
		}
		if !found && len(counters.Counters) > 0 {
			name = counters.Counters[0].Name
		}
		if name != "" {
			if _, _, qerr := perf.Query(ctx, s, perf.QueryRequest{
				EntityType:  "VirtualMachine",
				EntityID:    vm.MorId,
				Counters:    []string{name},
				IntervalSec: 20,
			}); qerr != nil {
				t.Logf("vcsim perf.Query is unavailable: %v", qerr)
			}
		}
	}

	evRes, _, err := events.Query(ctx, s, 0, 10, "info")
	if err != nil {
		t.Fatalf("events.Query: %v", err)
	}
	if evRes == nil {
		t.Fatalf("events.Query returned nil")
	}

	// Управление питанием через ops: приводим ВМ к poweredOff и обратно.
	if vm.PowerState == "poweredOn" {
		res, _, perr := ops.PowerOff(ctx, s, vm.MorId, true)
		if perr != nil {
			t.Fatalf("ops.PowerOff: %v", perr)
		}
		if res == nil || res.State != "success" {
			t.Fatalf("ops.PowerOff result: %+v", res)
		}
	}
	onRes, _, err := ops.PowerOn(ctx, s, vm.MorId)
	if err != nil {
		t.Fatalf("ops.PowerOn: %v", err)
	}
	if onRes == nil || onRes.State != "success" {
		t.Fatalf("ops.PowerOn result: %+v", onRes)
	}
	if vm.PowerState != "poweredOn" {
		offRes, _, oerr := ops.PowerOff(ctx, s, vm.MorId, true)
		if oerr != nil {
			t.Fatalf("ops.PowerOff (after PowerOn): %v", oerr)
		}
		if offRes == nil || offRes.State != "success" {
			t.Fatalf("ops.PowerOff result: %+v", offRes)
		}
	}

	// Конфигурация ВМ: чтение и изменение extraConfig через ops.
	cfg, _, err := ops.ConfigGet(ctx, s, vm.MorId)
	if err != nil {
		t.Fatalf("ops.ConfigGet: %v", err)
	}
	if cfg.NumCPUs <= 0 || len(cfg.Devices) == 0 {
		t.Fatalf("unexpected VM config: %+v", cfg)
	}
	if _, _, err := ops.ConfigSet(ctx, s, ops.ConfigSetRequest{
		MorID:       vm.MorId,
		ExtraConfig: map[string]string{"guestinfo.vpodtest": "1"},
		Confirm:     true,
	}); err != nil {
		t.Fatalf("ops.ConfigSet extraConfig: %v", err)
	}
	cfg, _, err = ops.ConfigGet(ctx, s, vm.MorId)
	if err != nil {
		t.Fatalf("ops.ConfigGet after set: %v", err)
	}
	if cfg.ExtraConfig["guestinfo.vpodtest"] != "1" {
		t.Fatalf("extraConfig was not applied: %v", cfg.ExtraConfig["guestinfo.vpodtest"])
	}
	if _, _, err := ops.ConfigSet(ctx, s, ops.ConfigSetRequest{
		MorID:             vm.MorId,
		ExtraConfigRemove: []string{"guestinfo.vpodtest"},
		Confirm:           true,
	}); err != nil {
		t.Fatalf("ops.ConfigSet remove extraConfig: %v", err)
	}

	// Снапшоты: создание, список, откат, удаление всех.
	snapRes, _, err := ops.SnapshotCreate(ctx, s, vm.MorId, "vcsim-snap", "test snapshot", false, false, true)
	if err != nil {
		t.Fatalf("ops.SnapshotCreate: %v", err)
	}
	if snapRes == nil || snapRes.State != "success" {
		t.Fatalf("ops.SnapshotCreate result: %+v", snapRes)
	}
	list, _, err := ops.SnapshotList(ctx, s, vm.MorId)
	if err != nil {
		t.Fatalf("ops.SnapshotList: %v", err)
	}
	if len(list.Snapshots) == 0 || list.CurrentID == "" {
		t.Fatalf("unexpected snapshot list: %+v", list)
	}
	revertRes, _, err := ops.SnapshotRevert(ctx, s, vm.MorId, list.Snapshots[0].ID, true)
	if err != nil {
		t.Fatalf("ops.SnapshotRevert: %v", err)
	}
	if revertRes == nil || revertRes.State != "success" {
		t.Fatalf("ops.SnapshotRevert result: %+v", revertRes)
	}
	removeAllRes, _, err := ops.SnapshotRemoveAll(ctx, s, vm.MorId, true)
	if err != nil {
		t.Fatalf("ops.SnapshotRemoveAll: %v", err)
	}
	if removeAllRes == nil || removeAllRes.State != "success" {
		t.Fatalf("ops.SnapshotRemoveAll result: %+v", removeAllRes)
	}

	// Скриншот: vcsim может не поддерживать CreateScreenshot_Task,
	// поэтому допускаем как успех, так и контрактную ошибку.
	if shot, _, serr := ops.Screenshot(ctx, s, vm.MorId); serr != nil {
		code := errs.CodeOf(serr)
		switch code {
		case errs.CodeUnsupportedVersion, errs.CodeNotImplemented, errs.CodeTaskFailed, errs.CodePropertyNotFound:
			t.Logf("vcsim vm.screenshot is unavailable (%s): %v", code, serr)
		default:
			t.Fatalf("ops.Screenshot unexpected error code %s: %v", code, serr)
		}
	} else if shot == nil || shot.DataBase64 == "" || shot.SizeBytes <= 0 || shot.MimeType == "" {
		t.Fatalf("ops.Screenshot returned empty result: %+v", shot)
	}

	// Операции хоста, которые vcsim эмулирует: maintenance mode,
	// advanced option, vSwitch и rescan хранилищ.
	if res, _, herr := ops.HostMaintenanceEnter(ctx, s, 0); herr != nil {
		t.Fatalf("ops.HostMaintenanceEnter: %v", herr)
	} else if res == nil {
		t.Fatalf("ops.HostMaintenanceEnter returned nil")
	}
	if res, _, herr := ops.HostMaintenanceExit(ctx, s); herr != nil {
		t.Fatalf("ops.HostMaintenanceExit: %v", herr)
	} else if res == nil {
		t.Fatalf("ops.HostMaintenanceExit returned nil")
	}
	if _, _, herr := ops.HostOptionSet(ctx, s, "/UserVars/ESXiShellTimeOut", "600"); herr != nil {
		t.Fatalf("ops.HostOptionSet: %v", herr)
	}
	if _, _, herr := ops.HostNetworkAddVSwitch(ctx, s, "vSwitchTest"); herr != nil {
		t.Fatalf("ops.HostNetworkAddVSwitch: %v", herr)
	}
	if _, _, herr := ops.HostStorageRescan(ctx, s); herr != nil {
		t.Fatalf("ops.HostStorageRescan: %v", herr)
	}
}
