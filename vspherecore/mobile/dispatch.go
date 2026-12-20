package mobile

import (
	"context"
	"encoding/json"
	"fmt"
	"runtime"
	"strings"
	"time"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/events"
	"app.vpod.core/internal/inventory"
	"app.vpod.core/internal/logbuf"
	"app.vpod.core/internal/ops"
	"app.vpod.core/internal/perf"
	"app.vpod.core/internal/sensors"
	"app.vpod.core/internal/session"
	"app.vpod.core/internal/ssh"
	"app.vpod.core/internal/tasks"
	"app.vpod.core/internal/transport"
)

type hostArgs struct {
	HostID string `json:"hostId"`
}

type probeArgs struct {
	URL         string `json:"url"`
	Legacy      bool   `json:"legacy"`
	AllowLegacy bool   `json:"allowLegacy"`
}

type connectArgs struct {
	HostID   string `json:"hostId"`
	URL      string `json:"url"`
	User     string `json:"user"`
	Password string `json:"password"`
	TLS      struct {
		Mode      string `json:"mode"`
		PinSHA256 string `json:"pinSha256"`
	} `json:"tls"`
	LegacyTLS bool   `json:"legacyTls"`
	Locale    string `json:"locale"`
}

type vmsArgs struct {
	HostID        string `json:"hostId"`
	IncludeConfig bool   `json:"includeConfig"`
}

type countersArgs struct {
	HostID  string `json:"hostId"`
	Refresh bool   `json:"refresh"`
}

type availableArgs struct {
	HostID     string `json:"hostId"`
	EntityType string `json:"entityType"`
	EntityID   string `json:"entityId"`
}

type perfQueryArgs struct {
	HostID      string   `json:"hostId"`
	EntityType  string   `json:"entityType"`
	EntityID    string   `json:"entityId"`
	Counters    []string `json:"counters"`
	StartMs     int64    `json:"startMs"`
	EndMs       int64    `json:"endMs"`
	IntervalSec int      `json:"intervalSec"`
}

type eventsArgs struct {
	HostID      string `json:"hostId"`
	SinceMs     int64  `json:"sinceMs"`
	Limit       int    `json:"limit"`
	MinSeverity string `json:"minSeverity"`
}

type tasksArgs struct {
	HostID string `json:"hostId"`
	Limit  int    `json:"limit"`
}

type sshExecArgs struct {
	HostID  string         `json:"hostId"`
	Command string         `json:"command"`
	Params  map[string]any `json:"params"`
}

type sshLogsArgs struct {
	HostID string `json:"hostId"`
	File   string `json:"file"`
	Lines  int    `json:"lines"`
}

type logsDrainArgs struct {
	SinceSeq int64 `json:"sinceSeq"`
}

type vmArgs struct {
	HostID string `json:"hostId"`
	MorID  string `json:"morId"`
}

type vmConfirmArgs struct {
	HostID  string `json:"hostId"`
	MorID   string `json:"morId"`
	Confirm bool   `json:"confirm"`
}

type taskStatusArgs struct {
	HostID  string `json:"hostId"`
	TaskKey string `json:"taskKey"`
}

type snapshotCreateArgs struct {
	HostID      string `json:"hostId"`
	MorID       string `json:"morId"`
	Name        string `json:"name"`
	Description string `json:"description"`
	Memory      bool   `json:"memory"`
	Quiesce     bool   `json:"quiesce"`
	Confirm     bool   `json:"confirm"`
}

type snapshotRevertArgs struct {
	HostID     string `json:"hostId"`
	MorID      string `json:"morId"`
	SnapshotID string `json:"snapshotId"`
	Confirm    bool   `json:"confirm"`
}

type snapshotRemoveArgs struct {
	HostID         string `json:"hostId"`
	MorID          string `json:"morId"`
	SnapshotID     string `json:"snapshotId"`
	RemoveChildren bool   `json:"removeChildren"`
	Confirm        bool   `json:"confirm"`
}

type vmConfigSetArgs struct {
	HostID            string            `json:"hostId"`
	MorID             string            `json:"morId"`
	NumCPUs           *int              `json:"numCpus"`
	MemoryMB          *int64            `json:"memoryMB"`
	ExtraConfig       map[string]string `json:"extraConfig"`
	ExtraConfigRemove []string          `json:"extraConfigRemove"`
	Confirm           bool              `json:"confirm"`
}

type vmDiskAddArgs struct {
	HostID     string `json:"hostId"`
	MorID      string `json:"morId"`
	CapacityGB int64  `json:"capacityGB"`
	Thin       bool   `json:"thin"`
	Datastore  string `json:"datastore"`
	Confirm    bool   `json:"confirm"`
}

type vmDeviceRemoveArgs struct {
	HostID    string `json:"hostId"`
	MorID     string `json:"morId"`
	DeviceKey int32  `json:"deviceKey"`
	Confirm   bool   `json:"confirm"`
}

type vmLinesArgs struct {
	HostID string `json:"hostId"`
	MorID  string `json:"morId"`
	Lines  int    `json:"lines"`
}

type hostOpRebootArgs struct {
	HostID  string `json:"hostId"`
	Confirm bool   `json:"confirm"`
	Reason  string `json:"reason"`
}

type hostOpShutdownArgs struct {
	HostID  string `json:"hostId"`
	Confirm bool   `json:"confirm"`
}

type hostMaintenanceEnterArgs struct {
	HostID     string `json:"hostId"`
	TimeoutSec int32  `json:"timeoutSec"`
}

type hostServiceSetArgs struct {
	HostID  string `json:"hostId"`
	ID      string `json:"id"`
	Enabled bool   `json:"enabled"`
}

type hostFirewallSetRulesetArgs struct {
	HostID  string `json:"hostId"`
	ID      string `json:"id"`
	Allowed bool   `json:"allowed"`
}

type hostNetworkAddVSwitchArgs struct {
	HostID string `json:"hostId"`
	Name   string `json:"name"`
}

type hostNetworkAddPortgroupArgs struct {
	HostID  string `json:"hostId"`
	Name    string `json:"name"`
	Vswitch string `json:"vswitch"`
	VlanID  int32  `json:"vlanId"`
}

type hostNetworkSetDnsArgs struct {
	HostID     string   `json:"hostId"`
	HostName   string   `json:"hostName"`
	DomainName string   `json:"domainName"`
	Servers    []string `json:"servers"`
}

type hostDatetimeSetNtpArgs struct {
	HostID  string   `json:"hostId"`
	Enabled bool     `json:"enabled"`
	Servers []string `json:"servers"`
}

type hostAccountAddArgs struct {
	HostID      string `json:"hostId"`
	ID          string `json:"id"`
	Password    string `json:"password"`
	Description string `json:"description"`
}

type hostLockdownSetArgs struct {
	HostID string `json:"hostId"`
	Mode   string `json:"mode"`
}

type hostOptionSetArgs struct {
	HostID string `json:"hostId"`
	Name   string `json:"name"`
	Value  any    `json:"value"`
}

type hostSnmpSetArgs struct {
	HostID  string `json:"hostId"`
	Enabled bool   `json:"enabled"`
	Target  string `json:"target"`
}

type hostLogsTailArgs struct {
	HostID string `json:"hostId"`
	File   string `json:"file"`
	Lines  int    `json:"lines"`
}

func decodeArgs(raw json.RawMessage, dst any) error {
	if err := json.Unmarshal(rawArgs(raw), dst); err != nil {
		return errs.New(errs.CodeInternal, "invalid args: "+err.Error(), "check the method schema", false, nil)
	}
	return nil
}

func resolveHostID(argHostID, envHostID string) string {
	if strings.TrimSpace(argHostID) != "" {
		return strings.TrimSpace(argHostID)
	}
	return strings.TrimSpace(envHostID)
}

func requireHostID(id string) error {
	if id == "" {
		return errs.New(errs.CodeInternal, "hostId is empty", "specify hostId in args or in the request envelope", false, nil)
	}
	return nil
}

// callHost runs fn inside session.Manager.Call (serialization + one relogin).
func callHost(ctx context.Context, hostID string, fn func(s *session.Session) error) error {
	if err := requireHostID(hostID); err != nil {
		return err
	}
	return session.Default().Call(ctx, hostID, fn)
}

// dispatch executes one contract method and returns data, warnings, the host
// API version for meta and an error.
func dispatch(ctx context.Context, method string, req requestEnvelope, start time.Time) (data any, warnings []string, apiVersion string, err error) {
	warnings = []string{}
	args := rawArgs(req.Args)

	switch method {
	case "core.version":
		return map[string]any{
			"core":    coreVersion,
			"govmomi": govmomiVersion(),
			"go":      runtime.Version(),
		}, warnings, "", nil

	case "tls.probe":
		var a probeArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		res, perr := transport.Probe(ctx, a.URL, a.Legacy || a.AllowLegacy)
		if perr != nil {
			return nil, warnings, "", perr
		}
		return res, warnings, "", nil

	case "session.connect":
		var a connectArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		mode := strings.TrimSpace(a.TLS.Mode)
		if mode == "" && a.LegacyTLS {
			mode = string(transport.Legacy)
		}
		res, cerr := session.Default().Connect(ctx, session.ConnectRequest{
			HostID:   hostID,
			URL:      a.URL,
			User:     a.User,
			Password: a.Password,
			TLSMode:  mode,
			Pin:      a.TLS.PinSHA256,
			Locale:   a.Locale,
		})
		if cerr != nil {
			return nil, warnings, "", cerr
		}
		return res, warnings, res.HostApiVersion, nil

	case "session.disconnect":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		if derr := requireHostID(hostID); derr != nil {
			return nil, warnings, "", derr
		}
		perf.Invalidate(hostID)
		if derr := session.Default().Disconnect(ctx, hostID); derr != nil {
			return nil, warnings, "", derr
		}
		return map[string]any{}, warnings, "", nil

	case "session.status":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		if herr := requireHostID(hostID); herr != nil {
			return nil, warnings, "", herr
		}
		st := session.Default().Status(hostID)
		return st, warnings, st.ApiVersion, nil

	case "host.about":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *inventory.About
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = inventory.AboutInfo(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.summary":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *inventory.HostSummary
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = inventory.Summary(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "inventory.vms":
		var a vmsArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var vms []inventory.VM
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			vms, warnings, e = inventory.VMs(ctx, s, a.IncludeConfig)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		if vms == nil {
			vms = []inventory.VM{}
		}
		return map[string]any{"vms": vms}, warnings, hostAPIVersion(hostID), nil

	case "inventory.datastores":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var dss []inventory.Datastore
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			dss, warnings, e = inventory.Datastores(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		if dss == nil {
			dss = []inventory.Datastore{}
		}
		return map[string]any{"datastores": dss}, warnings, hostAPIVersion(hostID), nil

	case "inventory.network":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var net *inventory.Network
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			net, warnings, e = inventory.NetworkInfo(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return net, warnings, hostAPIVersion(hostID), nil

	case "perf.counters":
		var a countersArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *perf.CountersResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = perf.Counters(ctx, s, a.Refresh)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "perf.available":
		var a availableArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *perf.AvailableResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = perf.Available(ctx, s, a.EntityType, a.EntityID)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "perf.query":
		var a perfQueryArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *perf.QueryResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = perf.Query(ctx, s, perf.QueryRequest{
				EntityType:  a.EntityType,
				EntityID:    a.EntityID,
				Counters:    a.Counters,
				StartMs:     a.StartMs,
				EndMs:       a.EndMs,
				IntervalSec: a.IntervalSec,
			})
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "events.query":
		var a eventsArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *events.QueryResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = events.Query(ctx, s, a.SinceMs, a.Limit, a.MinSeverity)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "tasks.recent":
		var a tasksArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *tasks.Result
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = tasks.Recent(ctx, s, a.Limit)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "sensors.list":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *sensors.ListResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = sensors.List(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "license.info":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *inventory.LicenseInfo
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = inventory.License(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "caps.detect":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *inventory.Caps
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = inventory.CapsDetect(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "ssh.status":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ssh.StatusResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ssh.Status(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "ssh.exec":
		var a sshExecArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ssh.ExecResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ssh.RunWhitelist(ctx, s, a.Command, a.Params)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "ssh.logs":
		var a sshLogsArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ssh.LogsResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ssh.Logs(ctx, s, a.File, a.Lines)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "logs.drain":
		var a logsDrainArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		lines, nextSeq := logbuf.Default().Drain(a.SinceSeq)
		if lines == nil {
			lines = []logbuf.Line{}
		}
		return map[string]any{"lines": lines, "nextSeq": nextSeq}, warnings, "", nil

	// --- Этап 10: управление питанием ВМ ---
	case "vm.powerOn":
		var a vmArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.PowerOn(ctx, s, a.MorID)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "vm.powerOff":
		var a vmConfirmArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.PowerOff(ctx, s, a.MorID, a.Confirm)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "vm.suspend":
		var a vmArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.Suspend(ctx, s, a.MorID)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "vm.reset":
		var a vmConfirmArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.Reset(ctx, s, a.MorID, a.Confirm)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "vm.shutdownGuest":
		var a vmConfirmArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.ShutdownGuest(ctx, s, a.MorID, a.Confirm)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "vm.rebootGuest":
		var a vmConfirmArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.RebootGuest(ctx, s, a.MorID, a.Confirm)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "vm.taskStatus":
		var a taskStatusArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.TaskStatus(ctx, s, a.TaskKey)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	// --- Этап 11: снапшоты ---
	case "snapshot.list":
		var a vmArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.SnapshotListResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.SnapshotList(ctx, s, a.MorID)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "snapshot.create":
		var a snapshotCreateArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.SnapshotCreate(ctx, s, a.MorID, a.Name, a.Description, a.Memory, a.Quiesce, a.Confirm)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "snapshot.revert":
		var a snapshotRevertArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.SnapshotRevert(ctx, s, a.MorID, a.SnapshotID, a.Confirm)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "snapshot.remove":
		var a snapshotRemoveArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.SnapshotRemove(ctx, s, a.MorID, a.SnapshotID, a.RemoveChildren, a.Confirm)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "snapshot.removeAll":
		var a vmConfirmArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.SnapshotRemoveAll(ctx, s, a.MorID, a.Confirm)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	// --- Этап 12: конфигурация ВМ ---
	case "vm.config.get":
		var a vmArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.ConfigInfo
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.ConfigGet(ctx, s, a.MorID)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "vm.config.set":
		var a vmConfigSetArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.ConfigSet(ctx, s, ops.ConfigSetRequest{
				MorID:             a.MorID,
				NumCPUs:           a.NumCPUs,
				MemoryMB:          a.MemoryMB,
				ExtraConfig:       a.ExtraConfig,
				ExtraConfigRemove: a.ExtraConfigRemove,
				Confirm:           a.Confirm,
			})
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "vm.disk.add":
		var a vmDiskAddArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.DiskAdd(ctx, s, ops.DiskAddRequest{
				MorID:      a.MorID,
				CapacityGB: a.CapacityGB,
				Thin:       a.Thin,
				Datastore:  a.Datastore,
				Confirm:    a.Confirm,
			})
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "vm.device.remove":
		var a vmDeviceRemoveArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.DeviceRemove(ctx, s, a.MorID, a.DeviceKey, a.Confirm)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	// --- Этап 13: экран ВМ и логи ---
	case "vm.screenshot":
		var a vmArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.ScreenshotResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.Screenshot(ctx, s, a.MorID)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "vm.logs":
		var a vmLinesArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.VMLogsResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.Logs(ctx, s, a.MorID, a.Lines)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	// --- Этап 14: управление хостом ---
	case "host.op.reboot":
		var a hostOpRebootArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostOpReboot(ctx, s, a.Confirm, a.Reason)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.op.shutdown":
		var a hostOpShutdownArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostOpShutdown(ctx, s, a.Confirm)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.op.maintenanceEnter":
		var a hostMaintenanceEnterArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostMaintenanceEnter(ctx, s, a.TimeoutSec)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.op.maintenanceExit":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.TaskResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostMaintenanceExit(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.service.list":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.HostServiceListResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostServiceList(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.service.set":
		var a hostServiceSetArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.HostServiceSetResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostServiceSet(ctx, s, a.ID, a.Enabled)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.firewall.setRuleset":
		var a hostFirewallSetRulesetArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res map[string]any
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostFirewallSetRuleset(ctx, s, a.ID, a.Allowed)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.network.addVSwitch":
		var a hostNetworkAddVSwitchArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res map[string]any
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostNetworkAddVSwitch(ctx, s, a.Name)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.network.addPortgroup":
		var a hostNetworkAddPortgroupArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res map[string]any
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostNetworkAddPortgroup(ctx, s, a.Name, a.Vswitch, a.VlanID)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.network.setDns":
		var a hostNetworkSetDnsArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res map[string]any
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostNetworkSetDns(ctx, s, a.HostName, a.DomainName, a.Servers)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.datetime.get":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.HostNtpInfo
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostDatetimeGet(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.snmp.get":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.HostSnmpInfo
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostSnmpGet(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.firewall.get":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ops.HostFirewallInfo
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostFirewallGet(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.datetime.setNtp":
		var a hostDatetimeSetNtpArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res map[string]any
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostDatetimeSetNtp(ctx, s, a.Enabled, a.Servers)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.account.add":
		var a hostAccountAddArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res map[string]any
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostAccountAdd(ctx, s, a.ID, a.Password, a.Description)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.lockdown.set":
		var a hostLockdownSetArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res map[string]any
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostLockdownSet(ctx, s, a.Mode)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.option.set":
		var a hostOptionSetArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		val := ""
		if a.Value != nil {
			if sv, ok := a.Value.(string); ok {
				val = sv
			} else {
				val = fmt.Sprint(a.Value)
			}
		}
		var res map[string]any
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostOptionSet(ctx, s, a.Name, val)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.storage.rescan":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res map[string]any
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostStorageRescan(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.snmp.set":
		var a hostSnmpSetArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res map[string]any
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostSnmpSet(ctx, s, a.Enabled, a.Target)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.patch.install":
		var a hostArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res map[string]any
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostPatchInstall(ctx, s)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil

	case "host.logs.tail":
		var a hostLogsTailArgs
		if err := decodeArgs(req.Args, &a); err != nil {
			return nil, warnings, "", err
		}
		hostID := resolveHostID(a.HostID, req.HostID)
		var res *ssh.LogsResult
		if herr := callHost(ctx, hostID, func(s *session.Session) error {
			var e error
			res, warnings, e = ops.HostLogsTail(ctx, s, a.File, a.Lines)
			return e
		}); herr != nil {
			return nil, warnings, "", herr
		}
		return res, warnings, hostAPIVersion(hostID), nil
	}

	if ops.IsReserved(method) {
		return nil, warnings, "", ops.NotImplemented(method)
	}
	_ = args
	logbuf.Default().Warn("core.call: unknown method %s", method)
	return nil, warnings, "", errs.New(errs.CodeNotImplemented,
		"unknown method: "+method,
		"available methods: core.version, tls.probe, session.*, host.about, host.summary, inventory.*, perf.*, events.query, tasks.recent, sensors.list, license.info, caps.detect, ssh.*, logs.drain, vm.*, snapshot.*, host.op.*, host.service.list, host.service.set, host.firewall.get, host.firewall.setRuleset, host.network.*, host.datetime.get, host.datetime.setNtp, host.account.add, host.lockdown.set, host.option.set, host.storage.rescan, host.snmp.get, host.snmp.set, host.logs.tail",
		false,
		map[string]any{"method": method})
}

var _ = fmt.Sprintf
