package mobile

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"runtime"
	"runtime/debug"
	"strings"
	"sync"
	"time"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/logbuf"
	"app.vpod.core/internal/session"
)

// coreVersion is the version of the Go core. It is shown on the About screen.
const coreVersion = "0.2.0"

// govmomiVersion returns the govmomi version embedded in the build.
func govmomiVersion() string {
	if bi, ok := debug.ReadBuildInfo(); ok {
		for _, dep := range bi.Deps {
			if dep.Path == "github.com/vmware/govmomi" {
				return dep.Version
			}
		}
	}
	return "v0.56.2"
}

func recoverErr(r any) error {
	logbuf.Default().Error("core: panic: %v\n%s", r, string(debug.Stack()))
	return errs.New(errs.CodeInternal, fmt.Sprintf("panic: %v", r), "internal core error; see logs.drain for details", false, nil)
}

// Init configures the core. configJSON is optional, e.g. {"maxLogLines":500}.
func Init(configJSON string) (err error) {
	defer func() {
		if r := recover(); r != nil {
			err = recoverErr(r)
		}
	}()
	cfg := struct {
		MaxLogLines int    `json:"maxLogLines"`
		SessionDir  string `json:"sessionDir"`
	}{}
	if strings.TrimSpace(configJSON) != "" {
		if e := json.Unmarshal([]byte(configJSON), &cfg); e != nil {
			return errs.New(errs.CodeInternal, "Init: invalid configuration JSON", `pass {} or {"maxLogLines":500}`, false, nil)
		}
	}
	if cfg.MaxLogLines > 0 {
		logbuf.SetMax(cfg.MaxLogLines)
	}
	if strings.TrimSpace(cfg.SessionDir) != "" {
		session.Default().SetStoreDir(cfg.SessionDir)
	}
	logbuf.Default().Info("core.init: version=%s go=%s govmomi=%s", coreVersion, runtime.Version(), govmomiVersion())
	return nil
}

// Call executes a method. requestJSON is the request envelope; the returned
// string is the success envelope. A failure is returned as a Go error whose
// message is the JSON error envelope.
func Call(method string, requestJSON string) (result string, err error) {
	start := time.Now()
	defer func() {
		if r := recover(); r != nil {
			result = ""
			err = recoverErr(r)
		}
	}()

	req := requestEnvelope{V: envelopeVersion}
	if strings.TrimSpace(requestJSON) != "" {
		if e := json.Unmarshal([]byte(requestJSON), &req); e != nil {
			return "", errs.New(errs.CodeInternal, "invalid request JSON", `expected envelope {"v":1,"method":"...","args":{}}`, false, nil)
		}
	}
	if req.V == 0 {
		req.V = envelopeVersion
	}
	if req.V != envelopeVersion {
		return "", errs.New(errs.CodeInternal, fmt.Sprintf("unsupported envelope version: %d", req.V), "v=1 is supported", false, nil)
	}
	m := strings.TrimSpace(method)
	if m == "" {
		m = strings.TrimSpace(req.Method)
	}
	if m == "" {
		return "", errs.New(errs.CodeInternal, "method is empty", "specify the method in the call argument or in the envelope method field", false, nil)
	}

	opID := strings.TrimSpace(req.OpID)
	if opID == "" {
		opID = newOpID()
	}
	timeoutSec := req.TimeoutSec
	if timeoutSec <= 0 {
		timeoutSec = defaultTimeoutSec(m)
		if m == "ssh.exec" && sshCommandName(req.Args) == "system.support.bundle" {
			timeoutSec = 600
		}
	}
	if maxSec := maxTimeoutSec(m); timeoutSec > maxSec {
		timeoutSec = maxSec
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(timeoutSec)*time.Second)
	defer cancel()
	if rerr := registerOp(opID, cancel); rerr != nil {
		return "", rerr
	}
	defer unregisterOp(opID)

	data, warnings, hostAPIVersion, herr := dispatch(ctx, m, req, start)
	if herr != nil {
		mapped := errs.FromError(herr)
		logbuf.Default().Error("core.call: method=%s code=%s durationMs=%d", m, mapped.Code, time.Since(start).Milliseconds())
		return "", mapped
	}
	if warnings == nil {
		warnings = []string{}
	}
	if data == nil {
		data = map[string]any{}
	}
	env := successEnvelope{
		V:        envelopeVersion,
		OK:       true,
		Data:     data,
		Warnings: warnings,
		Meta: responseMeta{
			HostApiVersion: hostAPIVersion,
			DurationMs:     time.Since(start).Milliseconds(),
		},
	}
	b, merr := json.Marshal(env)
	if merr != nil {
		return "", errs.New(errs.CodeInternal, "failed to serialize the response: "+merr.Error(), "", false, nil)
	}
	logbuf.Default().Info("core.call: method=%s ok durationMs=%d", m, env.Meta.DurationMs)
	return string(b), nil
}

// Cancel cancels a running call by opId. It is idempotent.
func Cancel(opId string) (err error) {
	defer func() {
		if r := recover(); r != nil {
			err = recoverErr(r)
		}
	}()
	id := strings.TrimSpace(opId)
	if id == "" {
		return errs.New(errs.CodeInternal, "opId is empty", "pass the opId from the request envelope", false, nil)
	}
	opMu.Lock()
	cancel := opRegistry[id]
	opMu.Unlock()
	if cancel == nil {
		return nil
	}
	cancel()
	logbuf.Default().Info("core.cancel: opId=%s cancelled", id)
	return nil
}

// Version returns the core version string.
func Version() (v string) {
	defer func() {
		if r := recover(); r != nil {
			v = coreVersion
		}
	}()
	return coreVersion
}

func defaultTimeoutSec(method string) int {
	if method == "perf.query" || strings.HasPrefix(method, "inventory.") {
		return 60
	}
	return 30
}

// maxTimeoutSec ограничивает timeoutSec из конверта. Для ssh.exec
// допускается 600 с: команда system.support.bundle (vm-support) длительная.
func maxTimeoutSec(method string) int {
	if method == "ssh.exec" {
		return 600
	}
	return 300
}

// sshCommandName извлекает имя whitelist-команды из args ssh.exec,
// чтобы назначить длительный таймаут для system.support.bundle.
func sshCommandName(raw json.RawMessage) string {
	if len(raw) == 0 {
		return ""
	}
	var a struct {
		Command string `json:"command"`
	}
	if err := json.Unmarshal(raw, &a); err != nil {
		return ""
	}
	return strings.TrimSpace(a.Command)
}

func newOpID() string {
	var b [16]byte
	if _, err := rand.Read(b[:]); err != nil {
		return fmt.Sprintf("op-%d", time.Now().UnixNano())
	}
	return hex.EncodeToString(b[:])
}

var (
	opMu       sync.Mutex
	opRegistry = map[string]context.CancelFunc{}
)

func registerOp(id string, cancel context.CancelFunc) error {
	opMu.Lock()
	defer opMu.Unlock()
	if _, exists := opRegistry[id]; exists {
		return errs.New(errs.CodeInternal, "opId is already running: "+id, "use a unique opId", false, nil)
	}
	opRegistry[id] = cancel
	return nil
}

func unregisterOp(id string) {
	opMu.Lock()
	delete(opRegistry, id)
	opMu.Unlock()
}

// hostAPIVersion returns the API version for a host if the session exists.
func hostAPIVersion(hostID string) string {
	if hostID == "" {
		return ""
	}
	return session.Default().ApiVersion(hostID)
}
