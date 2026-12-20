package mobile

import (
	"encoding/json"
	"strings"
	"testing"
)

func callJSON(t *testing.T, method, request string) (map[string]any, string) {
	t.Helper()
	out, err := Call(method, request)
	if err != nil {
		return nil, err.Error()
	}
	var env map[string]any
	if jerr := json.Unmarshal([]byte(out), &env); jerr != nil {
		t.Fatalf("response is not JSON: %v (%s)", jerr, out)
	}
	return env, out
}

func errCode(t *testing.T, raw string) string {
	t.Helper()
	var env struct {
		V     int  `json:"v"`
		OK    bool `json:"ok"`
		Error struct {
			Code    string `json:"code"`
			Message string `json:"message"`
			Hint    string `json:"hint"`
			Details any    `json:"details"`
		} `json:"error"`
	}
	if err := json.Unmarshal([]byte(raw), &env); err != nil {
		t.Fatalf("error is not JSON: %v (%s)", err, raw)
	}
	if env.V != 1 || env.OK || env.Error.Details == nil {
		t.Fatalf("unexpected error envelope: %s", raw)
	}
	return env.Error.Code
}

func TestInitAndVersion(t *testing.T) {
	if err := Init(""); err != nil {
		t.Fatalf("Init empty: %v", err)
	}
	if err := Init(`{"maxLogLines":200}`); err != nil {
		t.Fatalf("Init config: %v", err)
	}
	if err := Init("not json"); err == nil || errCode(t, err.Error()) != "INTERNAL" {
		t.Fatalf("Init bad json: %v", err)
	}
	if Version() != coreVersion {
		t.Fatalf("Version: %s", Version())
	}
}

func TestCoreVersion(t *testing.T) {
	env, raw := callJSON(t, "core.version", `{"v":1,"method":"core.version","args":{}}`)
	if env == nil {
		t.Fatalf("core.version failed: %s", raw)
	}
	if env["v"].(float64) != 1 || env["ok"] != true {
		t.Fatalf("bad envelope: %s", raw)
	}
	data := env["data"].(map[string]any)
	if data["core"] != coreVersion {
		t.Fatalf("core: %v", data["core"])
	}
	if !strings.Contains(data["govmomi"].(string), "v0.56.2") {
		t.Fatalf("govmomi: %v", data["govmomi"])
	}
	if !strings.HasPrefix(data["go"].(string), "go") {
		t.Fatalf("go: %v", data["go"])
	}
	if w, ok := env["warnings"].([]any); !ok || len(w) != 0 {
		t.Fatalf("warnings must be an empty array: %v", env["warnings"])
	}
	meta := env["meta"].(map[string]any)
	if _, ok := meta["durationMs"].(float64); !ok {
		t.Fatalf("meta.durationMs missing: %s", raw)
	}
	// method from the function argument, empty request.
	env2, raw2 := callJSON(t, "core.version", "")
	if env2 == nil {
		t.Fatalf("core.version via arg failed: %s", raw2)
	}
}

func TestErrors(t *testing.T) {
	if _, raw := callJSON(t, "nope.method", `{"v":1,"args":{}}`); errCode(t, raw) != "NOT_IMPLEMENTED" {
		t.Fatalf("unknown method: %s", raw)
	}
	if _, raw := callJSON(t, "vm.unknown", `{"v":1,"args":{}}`); errCode(t, raw) != "NOT_IMPLEMENTED" {
		t.Fatalf("reserved method: %s", raw)
	}
	if _, raw := callJSON(t, "host.op.reboot", `{"v":1,"args":{}}`); errCode(t, raw) != "INTERNAL" {
		t.Fatalf("implemented host.op.reboot without hostId: %s", raw)
	}
	if _, raw := callJSON(t, "vm.powerOn", `{"v":1,"args":{}}`); errCode(t, raw) != "INTERNAL" {
		t.Fatalf("vm.powerOn without hostId: %s", raw)
	}
	if _, raw := callJSON(t, "vm.powerOn", `{"v":1,"hostId":"esxi-6-7","args":{"morId":"vm-1"}}`); errCode(t, raw) != "SESSION_EXPIRED" {
		t.Fatalf("vm.powerOn without session: %s", raw)
	}
	if _, raw := callJSON(t, "host.account.add", `{"v":1,"hostId":"esxi-6-7","args":{"id":"vpoduser","password":"TopSecret123","description":"test"}}`); errCode(t, raw) != "SESSION_EXPIRED" {
		t.Fatalf("host.account.add without session: %s", raw)
	}
	if _, raw := callJSON(t, "host.account.add", `{"v":1,"hostId":"esxi-6-7","args":{"id":"vpoduser","password":"TopSecret123","description":"test"}}`); strings.Contains(raw, "TopSecret123") {
		t.Fatalf("password leaked in error: %s", raw)
	}
	if _, raw := callJSON(t, "core.version", `{bad`); errCode(t, raw) != "INTERNAL" {
		t.Fatalf("bad json: %s", raw)
	}
	if _, raw := callJSON(t, "core.version", `{"v":2}`); errCode(t, raw) != "INTERNAL" {
		t.Fatalf("bad version: %s", raw)
	}
	if _, raw := callJSON(t, "host.about", `{"v":1,"args":{}}`); errCode(t, raw) != "INTERNAL" {
		t.Fatalf("missing hostId: %s", raw)
	}
	if _, raw := callJSON(t, "host.about", `{"v":1,"hostId":"esxi-6-7","args":{}}`); errCode(t, raw) != "SESSION_EXPIRED" {
		t.Fatalf("no session: %s", raw)
	}
	if _, raw := callJSON(t, "tls.probe", `{"v":1,"args":{"url":"https://127.0.0.1:1/"}}`); errCode(t, raw) != "NETWORK_UNREACHABLE" {
		t.Fatalf("unreachable url: %s", raw)
	}
	if _, raw := callJSON(t, "tls.probe", `{"v":1,"args":{"url":""}}`); errCode(t, raw) != "INTERNAL" {
		t.Fatalf("empty url: %s", raw)
	}
}

func TestSessionStatusAndDisconnectWithoutSession(t *testing.T) {
	env, raw := callJSON(t, "session.status", `{"v":1,"hostId":"absent","args":{"hostId":"absent"}}`)
	if env == nil {
		t.Fatalf("session.status: %s", raw)
	}
	data := env["data"].(map[string]any)
	if data["connected"] != false {
		t.Fatalf("connected must be false: %s", raw)
	}
	if _, ok := data["lastError"].(string); !ok {
		t.Fatalf("lastError must be a string: %s", raw)
	}
	env, raw = callJSON(t, "session.disconnect", `{"v":1,"hostId":"absent","args":{"hostId":"absent"}}`)
	if env == nil {
		t.Fatalf("session.disconnect: %s", raw)
	}
}

func TestLogsDrain(t *testing.T) {
	env, raw := callJSON(t, "logs.drain", `{"v":1,"args":{"sinceSeq":0}}`)
	if env == nil {
		t.Fatalf("logs.drain: %s", raw)
	}
	data := env["data"].(map[string]any)
	lines, ok := data["lines"].([]any)
	if !ok {
		t.Fatalf("lines must be an array: %s", raw)
	}
	next, ok := data["nextSeq"].(float64)
	if !ok || next <= 0 {
		t.Fatalf("nextSeq: %s", raw)
	}
	for _, l := range lines {
		m := l.(map[string]any)
		for _, k := range []string{"seq", "tsMs", "level", "message"} {
			if _, ok := m[k]; !ok {
				t.Fatalf("log line missing %s: %v", k, m)
			}
		}
	}
}

func TestCancel(t *testing.T) {
	if err := Cancel(""); err == nil {
		t.Fatalf("empty opId must fail")
	}
	if err := Cancel("does-not-exist"); err != nil {
		t.Fatalf("cancel of unknown op must be a no-op: %v", err)
	}
}
