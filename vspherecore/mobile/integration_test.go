//go:build integration

// Интеграционный прогон ядра против реального ESXi 6.7 (только чтение).
// Запуск: ESXI_URL=... ESXI_USER=... ESXI_PASS=... go test -tags integration ./mobile -run TestIntegration -v
package mobile

import (
	"encoding/json"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"testing"
	"time"
)

type callResult struct {
	OK       bool
	Data     map[string]any
	RawData  json.RawMessage
	Warnings []string
	Meta     struct {
		HostApiVersion string `json:"hostApiVersion"`
		DurationMs     int64  `json:"durationMs"`
	}
	ErrorCode string
	ErrorRaw  string
	ErrorMsg  string
}

var rawResponses []string
var rawResponsesMu sync.Mutex

func doCall(method, hostID string, args any, timeoutSec int) callResult {
	req := map[string]any{"v": 1, "method": method, "args": args}
	if hostID != "" {
		req["hostId"] = hostID
	}
	if timeoutSec > 0 {
		req["timeoutSec"] = timeoutSec
	}
	b, _ := json.Marshal(req)
	out, err := Call(method, string(b))
	if err != nil {
		raw := err.Error()
		rawResponsesMu.Lock()
		rawResponses = append(rawResponses, raw)
		rawResponsesMu.Unlock()
		res := callResult{ErrorRaw: raw}
		var env struct {
			Error struct {
				Code    string `json:"code"`
				Message string `json:"message"`
			} `json:"error"`
		}
		if jerr := json.Unmarshal([]byte(raw), &env); jerr == nil {
			res.ErrorCode = env.Error.Code
			res.ErrorMsg = env.Error.Message
		}
		return res
	}
	rawResponsesMu.Lock()
	rawResponses = append(rawResponses, out)
	rawResponsesMu.Unlock()
	var env struct {
		OK       bool            `json:"ok"`
		Data     json.RawMessage `json:"data"`
		Warnings []string        `json:"warnings"`
		Meta     struct {
			HostApiVersion string `json:"hostApiVersion"`
			DurationMs     int64  `json:"durationMs"`
		} `json:"meta"`
	}
	if jerr := json.Unmarshal([]byte(out), &env); jerr != nil {
		return callResult{ErrorCode: "BAD_JSON", ErrorRaw: out}
	}
	res := callResult{OK: env.OK, RawData: env.Data, Warnings: env.Warnings, Meta: env.Meta}
	_ = json.Unmarshal(env.Data, &res.Data)
	return res
}

func requireOK(t *testing.T, name string, r callResult) {
	t.Helper()
	if !r.OK {
		t.Fatalf("%s: ошибка %s: %s", name, r.ErrorCode, r.ErrorRaw)
	}
}

func requireCode(t *testing.T, name string, r callResult, want string) {
	t.Helper()
	if r.OK {
		t.Fatalf("%s: ожидалась ошибка %s, получен успех: %s", name, want, string(r.RawData))
	}
	if r.ErrorCode != want {
		t.Fatalf("%s: ожидался код %s, получен %s: %s", name, want, r.ErrorCode, r.ErrorRaw)
	}
}

func readPin(t *testing.T, name string) string {
	if v := strings.TrimSpace(os.Getenv("ESXI_PIN")); v != "" && name == "esxi.sha256" {
		return v
	}
	b, err := os.ReadFile(filepath.Join("..", "..", ".tofu", name))
	if err != nil {
		t.Fatalf("не удалось прочитать пин %s: %v", name, err)
	}
	return strings.TrimSpace(string(b))
}

func TestIntegration(t *testing.T) {
	url := strings.TrimSpace(os.Getenv("ESXI_URL"))
	user := strings.TrimSpace(os.Getenv("ESXI_USER"))
	pass := os.Getenv("ESXI_PASS")
	if url == "" || user == "" || pass == "" {
		t.Skip("ESXI_URL/ESXI_USER/ESXI_PASS не заданы")
	}
	pin := readPin(t, "esxi.sha256")
	sshPin := readPin(t, "esxi_ssh.sha256")
	hostID := "esxi-6-7"

	if err := Init(`{"maxLogLines":500}`); err != nil {
		t.Fatalf("Init: %v", err)
	}

	// 1. core.version
	r := doCall("core.version", "", map[string]any{}, 0)
	requireOK(t, "core.version", r)
	t.Logf("core.version: %v", r.Data)

	// 2. tls.probe
	r = doCall("tls.probe", "", map[string]any{"url": url}, 0)
	requireOK(t, "tls.probe", r)
	if r.Data["sha256"] != pin {
		t.Fatalf("tls.probe sha256=%v, ожидался пин %s", r.Data["sha256"], pin)
	}
	t.Logf("tls.probe: sha256=%v protocol=%v cipher=%v notAfter=%v", r.Data["sha256"], r.Data["protocol"], r.Data["cipher"], r.Data["notAfter"])

	// 3. session.connect (tofu + pin)
	t0 := time.Now()
	r = doCall("session.connect", hostID, map[string]any{
		"url": url, "user": user, "password": pass,
		"tls":    map[string]any{"mode": "tofu", "pinSha256": pin},
		"locale": "en",
	}, 30)
	requireOK(t, "session.connect", r)
	if r.Meta.HostApiVersion == "" {
		t.Fatalf("meta.hostApiVersion пуст: %s", string(r.RawData))
	}
	t.Logf("session.connect: api=%v product=%v build=%v role=%v permissions=%d durationMs=%d (wall=%d)",
		r.Data["hostApiVersion"], r.Data["productVersion"], r.Data["build"], r.Data["role"], len(r.Data["permissions"].([]any)), r.Meta.DurationMs, time.Since(t0).Milliseconds())
	if r.Data["role"] != "Admin" {
		t.Errorf("ожидалась роль Admin, получено %v", r.Data["role"])
	}

	// 4. session.status + повторный connect (переиспользование сессии)
	r = doCall("session.status", hostID, map[string]any{"hostId": hostID}, 0)
	requireOK(t, "session.status", r)
	if r.Data["connected"] != true || r.Data["apiVersion"] == "" {
		t.Fatalf("session.status: %v", r.Data)
	}
	r = doCall("session.connect", hostID, map[string]any{
		"url": url, "user": user, "password": pass,
		"tls": map[string]any{"mode": "tofu", "pinSha256": pin},
	}, 30)
	requireOK(t, "session.connect (повторный)", r)

	// 5. host.about
	r = doCall("host.about", hostID, map[string]any{"hostId": hostID}, 0)
	requireOK(t, "host.about", r)
	t.Logf("host.about: %v", r.Data)
	if r.Data["version"] != "6.7.0" || r.Data["build"] != "17167734" || r.Data["apiVersion"] != "6.7.3" {
		t.Errorf("неожиданная версия: %v build=%v api=%v", r.Data["version"], r.Data["build"], r.Data["apiVersion"])
	}

	// 6. host.summary
	r = doCall("host.summary", hostID, map[string]any{"hostId": hostID}, 0)
	requireOK(t, "host.summary", r)
	summaryMs := r.Meta.DurationMs
	t.Logf("host.summary: durationMs=%d warnings=%v data=%v", summaryMs, r.Warnings, r.Data)
	if r.Meta.HostApiVersion == "" {
		t.Errorf("host.summary: meta.hostApiVersion пуст")
	}

	// 7. inventory.vms
	r = doCall("inventory.vms", hostID, map[string]any{"hostId": hostID}, 0)
	requireOK(t, "inventory.vms", r)
	vms := r.Data["vms"].([]any)
	t.Logf("inventory.vms: %d ВМ, durationMs=%d warnings=%v", len(vms), r.Meta.DurationMs, r.Warnings)
	var poweredOnID, poweredOffID string
	for _, v := range vms {
		vm := v.(map[string]any)
		t.Logf("  ВМ %v: name=%v power=%v cpu=%v mem=%v guest=%v tools=%v snapshots=%v",
			vm["morId"], vm["name"], vm["powerState"], vm["numCpu"], vm["memoryMB"], vm["guestFullName"], vm["toolsStatus"], vm["snapshotCount"])
		if vm["powerState"] == "poweredOn" && poweredOnID == "" {
			poweredOnID = vm["morId"].(string)
		}
		if vm["powerState"] == "poweredOff" && poweredOffID == "" {
			poweredOffID = vm["morId"].(string)
		}
	}
	if len(vms) == 0 {
		t.Fatalf("ВМ не найдены")
	}
	r = doCall("inventory.vms", hostID, map[string]any{"hostId": hostID, "includeConfig": true}, 0)
	requireOK(t, "inventory.vms includeConfig", r)
	if _, ok := r.Data["vms"].([]any)[0].(map[string]any)["config"]; !ok {
		t.Errorf("includeConfig: поле config отсутствует")
	}

	// 8. inventory.datastores
	r = doCall("inventory.datastores", hostID, map[string]any{"hostId": hostID}, 0)
	requireOK(t, "inventory.datastores", r)
	dss := r.Data["datastores"].([]any)
	t.Logf("inventory.datastores: %d шт.", len(dss))
	for _, d := range dss {
		ds := d.(map[string]any)
		t.Logf("  ds %v: name=%v type=%v capacity=%v free=%v accessible=%v", ds["morId"], ds["name"], ds["type"], ds["capacityBytes"], ds["freeBytes"], ds["accessible"])
	}

	// 9. inventory.network
	r = doCall("inventory.network", hostID, map[string]any{"hostId": hostID}, 0)
	requireOK(t, "inventory.network", r)
	t.Logf("inventory.network: pnic=%d vnic=%d vswitch=%d", len(r.Data["pnic"].([]any)), len(r.Data["vnic"].([]any)), len(r.Data["vswitch"].([]any)))

	// 10. perf.counters
	r = doCall("perf.counters", hostID, map[string]any{"hostId": hostID}, 60)
	requireOK(t, "perf.counters", r)
	counters := r.Data["counters"].([]any)
	t.Logf("perf.counters: %d счётчиков, durationMs=%d", len(counters), r.Meta.DurationMs)
	r = doCall("perf.counters", hostID, map[string]any{"hostId": hostID, "refresh": true}, 60)
	requireOK(t, "perf.counters refresh", r)

	// 11. perf.available host / VM
	r = doCall("perf.available", hostID, map[string]any{"hostId": hostID, "entityType": "HostSystem", "entityId": ""}, 60)
	requireOK(t, "perf.available host", r)
	hostAvail := r.Data["counters"].([]any)
	t.Logf("perf.available HostSystem: %d имён, durationMs=%d warnings=%v", len(hostAvail), r.Meta.DurationMs, r.Warnings)
	if poweredOnID != "" {
		r = doCall("perf.available", hostID, map[string]any{"hostId": hostID, "entityType": "VirtualMachine", "entityId": poweredOnID}, 60)
		requireOK(t, "perf.available vm", r)
		t.Logf("perf.available VM %s: %d имён, warnings=%v", poweredOnID, len(r.Data["counters"].([]any)), r.Warnings)
	}

	// 12. perf.query host за час (20 с)
	nowMs := time.Now().UnixMilli()
	r = doCall("perf.query", hostID, map[string]any{
		"hostId": hostID, "entityType": "HostSystem", "entityId": "",
		"counters":    []string{"cpu.usage.average", "mem.usage.average"},
		"startMs":     nowMs - int64(time.Hour/time.Millisecond),
		"endMs":       nowMs,
		"intervalSec": 20,
	}, 60)
	requireOK(t, "perf.query host", r)
	series := r.Data["series"].([]any)
	t.Logf("perf.query host: durationMs=%d series=%d missing=%v warnings=%v", r.Meta.DurationMs, len(series), r.Data["missing"], r.Warnings)
	for _, s := range series {
		se := s.(map[string]any)
		pts := se["points"].([]any)
		first := pts[0].([]any)
		last := pts[len(pts)-1].([]any)
		t.Logf("  series %v unit=%v points=%d first=[%v,%v] last=[%v,%v]", se["counter"], se["unit"], len(pts), first[0], first[1], last[0], last[1])
		if se["unit"] != "pct" {
			t.Errorf("ожидался unit=pct, получено %v", se["unit"])
		}
	}
	if len(series) == 0 {
		t.Fatalf("perf.query не вернул серий")
	}

	// 13. perf.query interval 300 → UNSUPPORTED_VERSION
	r = doCall("perf.query", hostID, map[string]any{
		"hostId": hostID, "entityType": "HostSystem", "entityId": "",
		"counters":    []string{"cpu.usage.average"},
		"startMs":     nowMs - int64(time.Hour/time.Millisecond),
		"endMs":       nowMs,
		"intervalSec": 300,
	}, 60)
	requireCode(t, "perf.query 300", r, "UNSUPPORTED_VERSION")
	t.Logf("perf.query 300: %s", r.ErrorMsg)

	// 14. perf.query выключенной ВМ → пустые series и missing
	if poweredOffID != "" {
		r = doCall("perf.query", hostID, map[string]any{
			"hostId": hostID, "entityType": "VirtualMachine", "entityId": poweredOffID,
			"counters":    []string{"cpu.usage.average"},
			"startMs":     nowMs - int64(time.Hour/time.Millisecond),
			"endMs":       nowMs,
			"intervalSec": 20,
		}, 60)
		requireOK(t, "perf.query poweredOff VM", r)
		t.Logf("perf.query VM %s: series=%d missing=%v warnings=%v", poweredOffID, len(r.Data["series"].([]any)), r.Data["missing"], r.Warnings)
	}

	// 15. events.query
	r = doCall("events.query", hostID, map[string]any{"hostId": hostID, "sinceMs": nowMs - 24*3600*1000, "limit": 10, "minSeverity": "info"}, 30)
	requireOK(t, "events.query", r)
	evs := r.Data["events"].([]any)
	t.Logf("events.query: %d событий, warnings=%v", len(evs), r.Warnings)
	for i, e := range evs {
		if i >= 3 {
			break
		}
		ev := e.(map[string]any)
		t.Logf("  event key=%v ts=%v type=%v severity=%v vm=%v msg=%v", ev["key"], ev["tsMs"], ev["type"], ev["severity"], ev["vmMor"], ev["message"])
	}

	// 15b. tasks.recent (этап 7): лента последних задач TaskManager.recentTask.
	r = doCall("tasks.recent", hostID, map[string]any{"hostId": hostID, "limit": 20}, 30)
	requireOK(t, "tasks.recent", r)
	tasksList := r.Data["tasks"].([]any)
	t.Logf("tasks.recent: %d задач, warnings=%v", len(tasksList), r.Warnings)
	for i, item := range tasksList {
		if i >= 3 {
			break
		}
		tk := item.(map[string]any)
		t.Logf("  task key=%v ts=%v state=%v progress=%v desc=%v entity=%v", tk["key"], tk["tsMs"], tk["state"], tk["progress"], tk["description"], tk["entityName"])
	}

	// 16. sensors.list
	r = doCall("sensors.list", hostID, map[string]any{"hostId": hostID}, 0)
	requireOK(t, "sensors.list", r)
	t.Logf("sensors.list: %d датчиков, warnings=%v", len(r.Data["sensors"].([]any)), r.Warnings)

	// 17. license.info
	r = doCall("license.info", hostID, map[string]any{"hostId": hostID}, 60)
	requireOK(t, "license.info", r)
	t.Logf("license.info: edition=%v name=%v isFree=%v expiresAt=%v keys=%v warnings=%v", r.Data["edition"], r.Data["name"], r.Data["isFree"], r.Data["expiresAt"], r.Data["keys"], r.Warnings)
	if r.Data["isFree"] != false {
		t.Errorf("ожидалось isFree=false, получено %v", r.Data["isFree"])
	}

	// 18. caps.detect
	r = doCall("caps.detect", hostID, map[string]any{"hostId": hostID}, 60)
	requireOK(t, "caps.detect", r)
	t.Logf("caps.detect: %v warnings=%v", r.Data, r.Warnings)
	if r.Data["canWrite"] != true || r.Data["role"] != "Admin" {
		t.Errorf("caps.detect: неожиданные canWrite/role: %v", r.Data)
	}

	// 18b. vm.screenshot: CreateScreenshot_Task работает на ESXi 6.7
	// (задача создаёт временный PNG на датасторе, операция только чтение).
	if poweredOnID != "" {
		r = doCall("vm.screenshot", hostID, map[string]any{"hostId": hostID, "morId": poweredOnID}, 30)
		requireOK(t, "vm.screenshot", r)
		size := r.Data["sizeBytes"]
		if size == nil || size.(float64) <= 0 {
			t.Errorf("vm.screenshot: пустой sizeBytes: %v", r.Data["sizeBytes"])
		}
		t.Logf("vm.screenshot VM %s: mime=%v size=%v dims=%vx%v durationMs=%d",
			poweredOnID, r.Data["mimeType"], r.Data["sizeBytes"], r.Data["width"], r.Data["height"], r.Meta.DurationMs)
	}

	// 19. ssh.status
	r = doCall("ssh.status", hostID, map[string]any{"hostId": hostID}, 30)
	requireOK(t, "ssh.status", r)
	t.Logf("ssh.status: %v warnings=%v", r.Data, r.Warnings)
	if r.Data["enabled"] != true || r.Data["reachable"] != true {
		t.Fatalf("SSH недоступен: %v", r.Data)
	}
	if r.Data["hostKeySha256"] != sshPin {
		t.Errorf("ssh host key: получено %v, ожидался пин %s", r.Data["hostKeySha256"], sshPin)
	}

	// 20. ssh.exec whitelist
	r = doCall("ssh.exec", hostID, map[string]any{"hostId": hostID, "command": "system.version.get", "params": map[string]any{"format": "keyvalue"}}, 30)
	requireOK(t, "ssh.exec system.version.get", r)
	t.Logf("ssh.exec system.version.get: exit=%v durationMs=%v stdout=%q", r.Data["exitCode"], r.Data["durationMs"], r.Data["stdout"])
	verOut := r.Data["stdout"].(string)
	if !strings.Contains(verOut, "VMware ESXi") || !strings.Contains(verOut, "6.7.0") {
		t.Errorf("неожиданный вывод version.get: %q", verOut)
	}
	r = doCall("ssh.exec", hostID, map[string]any{"hostId": hostID, "command": "license.show"}, 30)
	requireOK(t, "ssh.exec license.show", r)
	out := r.Data["stdout"].(string)
	t.Logf("ssh.exec license.show: замаскированный вывод, %d байт", len(out))
	keyRe := regexp.MustCompile(`[A-Z0-9]{5}(?:-[A-Z0-9]{5}){4,}`)
	if keyRe.MatchString(out) {
		t.Errorf("серийный номер лицензии не замаскирован")
	}
	if !strings.Contains(out, "serial: ****") {
		t.Errorf("строка serial отсутствует или не замаскирована")
	}
	r = doCall("ssh.exec", hostID, map[string]any{"hostId": hostID, "command": "rm -rf /"}, 30)
	requireCode(t, "ssh.exec вне whitelist", r, "INTERNAL")
	r = doCall("ssh.exec", hostID, map[string]any{"hostId": hostID, "command": "system.settings.advanced.get", "params": map[string]any{"path": "/Config/HostAgent/maxSessions"}}, 30)
	requireCode(t, "ssh.exec path вне whitelist", r, "INTERNAL")

	// 21. ssh.logs
	r = doCall("ssh.logs", hostID, map[string]any{"hostId": hostID, "file": "vmkernel.log", "lines": 5}, 30)
	requireOK(t, "ssh.logs", r)
	t.Logf("ssh.logs vmkernel.log: %d строк", len(r.Data["lines"].([]any)))
	if len(r.Data["lines"].([]any)) == 0 {
		t.Errorf("ssh.logs вернул пустой список")
	}

	// 22. logs.drain: пароль не встречается
	r = doCall("logs.drain", "", map[string]any{"sinceSeq": 0}, 0)
	requireOK(t, "logs.drain", r)
	lines := r.Data["lines"].([]any)
	nextSeq := r.Data["nextSeq"].(float64)
	t.Logf("logs.drain: %d строк, nextSeq=%v", len(lines), nextSeq)
	if len(lines) == 0 {
		t.Errorf("logs.drain пуст")
	}
	r = doCall("logs.drain", "", map[string]any{"sinceSeq": int64(nextSeq)}, 0)
	requireOK(t, "logs.drain 2", r)

	// 23. Неверный пароль: AUTH_FAILED без повторов.
	// ESXi сам задерживает ответ на неверный логин (~5-7 с), поэтому отсутствие
	// повторов проверяем по логу ядра: одна попытка = одна запись
	// "Login отклонён" (то есть ровно один вызов Login).
	countRejected := func() int {
		lr := doCall("logs.drain", "", map[string]any{"sinceSeq": 0}, 0)
		if !lr.OK {
			return -1
		}
		n := 0
		for _, l := range lr.Data["lines"].([]any) {
			if strings.Contains(l.(map[string]any)["message"].(string), "Login rejected") {
				n++
			}
		}
		return n
	}
	badPass := "vpod-invalid-password-0000"
	badBefore := countRejected()
	badStart := time.Now()
	r = doCall("session.connect", "esxi-bad", map[string]any{
		"url": url, "user": user, "password": badPass,
		"tls": map[string]any{"mode": "tofu", "pinSha256": pin},
	}, 30)
	requireCode(t, "session.connect неверный пароль", r, "AUTH_FAILED")
	badMs := time.Since(badStart).Milliseconds()
	t.Logf("неверный пароль: AUTH_FAILED за %d мс (задержка ESXi), сообщение: %s", badMs, r.ErrorMsg)
	badAfter := countRejected()
	if badAfter != badBefore+1 {
		t.Errorf("после одной попытки записей Login отклонён %d → %d (ожидалось +1): похоже на повторы логина", badBefore, badAfter)
	}
	r = doCall("session.connect", "esxi-bad", map[string]any{
		"url": url, "user": user, "password": badPass,
		"tls": map[string]any{"mode": "tofu", "pinSha256": pin},
	}, 30)
	requireCode(t, "session.connect неверный пароль (2)", r, "AUTH_FAILED")
	badAfter2 := countRejected()
	if badAfter2 != badAfter+1 {
		t.Errorf("после второй попытки записей Login отклонён %d → %d (ожидалось +1)", badAfter, badAfter2)
	}
	r = doCall("session.status", "esxi-bad", map[string]any{"hostId": "esxi-bad"}, 0)
	requireOK(t, "session.status esxi-bad", r)
	if r.Data["connected"] != false {
		t.Errorf("session.status после AUTH_FAILED: %v", r.Data)
	}

	// 24. Недоступный хост
	r = doCall("session.connect", "unreachable", map[string]any{
		"url": "https://127.0.0.1:1/", "user": user, "password": pass,
		"tls": map[string]any{"mode": "strict"},
	}, 5)
	requireCode(t, "session.connect недоступный хост", r, "NETWORK_UNREACHABLE")
	t.Logf("недоступный хост: %s", r.ErrorMsg)

	// 25. strict без пина → TLS_UNTRUSTED (самоподписанный сертификат)
	r = doCall("session.connect", "esxi-strict", map[string]any{
		"url": url, "user": user, "password": pass,
		"tls": map[string]any{"mode": "strict"},
	}, 15)
	requireCode(t, "session.connect strict", r, "TLS_UNTRUSTED")
	t.Logf("strict: %s", r.ErrorMsg)

	// 26. tofu с неверным пином → TLS_PIN_MISMATCH с обоими отпечатками
	wrongPin := strings.Repeat("00", 32)
	r = doCall("session.connect", "esxi-wrongpin", map[string]any{
		"url": url, "user": user, "password": pass,
		"tls": map[string]any{"mode": "tofu", "pinSha256": wrongPin},
	}, 15)
	requireCode(t, "session.connect неверный пин", r, "TLS_PIN_MISMATCH")
	t.Logf("неверный пин: %s", r.ErrorRaw)
	if !strings.Contains(r.ErrorRaw, "expected") || !strings.Contains(r.ErrorRaw, "got") {
		t.Errorf("TLS_PIN_MISMATCH без обоих отпечатков: %s", r.ErrorRaw)
	}

	// 27. Cancel(opId)
	cancelDone := make(chan callResult, 1)
	go func() {
		req := map[string]any{"v": 1, "method": "tls.probe", "opId": "cancel-test-op", "timeoutSec": 20, "args": map[string]any{"url": "https://10.255.255.1/"}}
		b, _ := json.Marshal(req)
		_, err := Call("tls.probe", string(b))
		res := callResult{OK: err == nil}
		if err != nil {
			res.ErrorRaw = err.Error()
			var env struct {
				Error struct {
					Code string `json:"code"`
				} `json:"error"`
			}
			if json.Unmarshal([]byte(err.Error()), &env) == nil {
				res.ErrorCode = env.Error.Code
			}
		}
		cancelDone <- res
	}()
	time.Sleep(400 * time.Millisecond)
	if cerr := Cancel("cancel-test-op"); cerr != nil {
		t.Errorf("Cancel: %v", cerr)
	}
	select {
	case cr := <-cancelDone:
		t.Logf("Cancel(opId): код=%s (raw=%s)", cr.ErrorCode, cr.ErrorRaw)
		if cr.ErrorCode != "CANCELLED" && cr.ErrorCode != "TIMEOUT" && cr.ErrorCode != "NETWORK_UNREACHABLE" {
			t.Errorf("Cancel: неожиданный код %s", cr.ErrorCode)
		}
	case <-time.After(10 * time.Second):
		t.Errorf("Cancel: вызов не завершился за 10 с")
	}

	// 28. session.disconnect
	r = doCall("session.disconnect", hostID, map[string]any{"hostId": hostID}, 0)
	requireOK(t, "session.disconnect", r)
	r = doCall("session.status", hostID, map[string]any{"hostId": hostID}, 0)
	requireOK(t, "session.status после disconnect", r)
	if r.Data["connected"] != false {
		t.Errorf("сессия не закрыта: %v", r.Data)
	}
	r = doCall("host.about", hostID, map[string]any{"hostId": hostID}, 0)
	requireCode(t, "host.about после disconnect", r, "SESSION_EXPIRED")

	// 29. Секреты не должны встречаться ни в одном ответе и в логах.
	rawResponsesMu.Lock()
	all := strings.Join(rawResponses, "\n")
	rawResponsesMu.Unlock()
	if strings.Contains(all, pass) {
		t.Errorf("ПАРОЛЬ НАЙДЕН В ОТВЕТАХ ЯДРА")
	}
	if strings.Contains(all, badPass) {
		t.Errorf("НЕВЕРНЫЙ ПАРОЛЬ НАЙДЕН В ОТВЕТАХ ЯДРА")
	}
	r = doCall("logs.drain", "", map[string]any{"sinceSeq": 0}, 0)
	requireOK(t, "logs.drain финальный", r)
	logRaw, _ := json.Marshal(r.Data)
	if strings.Contains(string(logRaw), pass) || strings.Contains(string(logRaw), badPass) {
		t.Errorf("ПАРОЛЬ НАЙДЕН В ЛОГАХ")
	}
	t.Logf("проверка секретов: пройдена (ответов=%d, лог-строк=%d)", len(rawResponses), len(r.Data["lines"].([]any)))
}
