// Package compat хранит реестр минимальных версий API vSphere для
// свойств и методов, которые используются ядром. Реестр позволяет
// деградировать на старых хостах (5.x/6.x), а не падать.
package compat

import (
	"strconv"
	"strings"
)

// minAPIVersion — минимальная версия API для возможности (свойства/метода).
var minAPIVersion = map[string]string{
	// ВМ: питание и общие операции.
	"VirtualMachine.PowerOn":                      "5.0",
	"VirtualMachine.PowerOff":                     "5.0",
	"VirtualMachine.Suspend":                      "5.0",
	"VirtualMachine.Reset":                        "5.0",
	"VirtualMachine.ShutdownGuest":                "5.0",
	"VirtualMachine.RebootGuest":                  "5.0",
	"VirtualMachine.ReconfigVM_Task":              "5.0",
	"VirtualMachine.CreateSnapshot_Task":          "5.0",
	"VirtualMachine.RevertToCurrentSnapshot_Task": "5.0",
	"VirtualMachine.RevertToSnapshot_Task":        "5.0",
	"VirtualMachine.RemoveSnapshot_Task":          "5.0",
	"VirtualMachine.RemoveAllSnapshots_Task":      "5.0",
	// Скриншот: SOAP CreateScreenshot_Task документирован с vSphere API 4.0
	// и фактически работает на ESXi 6.7 (проверено на 6.7.0 build 17167734).
	"VirtualMachine.Screenshot":            "5.0",
	"VirtualMachine.CreateScreenshot":      "4.0",
	"VirtualMachine.CreateScreenshot_Task": "4.0",

	// Хост: управление.
	"HostSystem.RebootHost_Task":                      "5.0",
	"HostSystem.ShutdownHost_Task":                    "5.0",
	"HostSystem.EnterMaintenanceMode_Task":            "5.0",
	"HostSystem.ExitMaintenanceMode_Task":             "5.0",
	"HostServiceSystem.Start":                         "5.0",
	"HostServiceSystem.Stop":                          "5.0",
	"HostFirewallSystem.UpdateRuleset":                "5.0",
	"HostNetworkSystem.AddVirtualSwitch":              "5.0",
	"HostNetworkSystem.AddPortGroup":                  "5.0",
	"HostNetworkSystem.UpdateDnsConfig":               "5.0",
	"HostDateTimeSystem.UpdateDateTimeConfig":         "5.0",
	"HostDateTimeSystem.UpdateDateTimeConfig.Enabled": "7.0.3.0",
	"HostSnmpSystem.ReconfigureSnmpAgent":             "5.0",
	"HostSnmpSystem.UpdateSnmpAgentConfig":            "5.0",
	"HostLocalAccountManager.CreateUser":              "5.0",
	"HostStorageSystem.RescanAllHba":                  "5.0",
	"HostStorageSystem.RescanVmfs":                    "5.0",
	"OptionManager.UpdateOptions":                     "5.0",
	"HostPatchManager":                                "5.0",
	"HostCertificateManager":                          "7.0.0",
	"HostAccessManager.ChangeLockdownMode":            "5.0",
	"TaskManager.CreateCollectorForTasks":             "6.5",
	"Datastore.Download":                              "5.0",
}

// ParseVersion возвращает major и minor из строки вида "6.7.0".
// Для нераспознанной строки возвращает 0, 0.
func ParseVersion(v string) (major, minor int) {
	parts := parseComponents(v)
	if len(parts) < 1 {
		return 0, 0
	}
	major = parts[0]
	if len(parts) > 1 {
		minor = parts[1]
	}
	return major, minor
}

func parseComponents(v string) []int {
	s := strings.TrimSpace(v)
	if s == "" {
		return nil
	}
	// Отбрасываем суффиксы вида "6.7.0-rc1" или "6.7.0.1".
	fields := strings.FieldsFunc(s, func(r rune) bool {
		return r == '.' || r == '-' || r == '_' || r == '+' || r == ' '
	})
	out := make([]int, 0, len(fields))
	for _, f := range fields {
		// Берём ведущие цифры компонента.
		end := 0
		for end < len(f) && f[end] >= '0' && f[end] <= '9' {
			end++
		}
		if end == 0 {
			break
		}
		n, err := strconv.Atoi(f[:end])
		if err != nil {
			break
		}
		out = append(out, n)
	}
	return out
}

// compareVersions сравнивает версии покомпонентно, отсутствующие
// компоненты считаются нулями.
func compareVersions(a, b string) int {
	pa := parseComponents(a)
	pb := parseComponents(b)
	n := len(pa)
	if len(pb) > n {
		n = len(pb)
	}
	for i := 0; i < n; i++ {
		var x, y int
		if i < len(pa) {
			x = pa[i]
		}
		if i < len(pb) {
			y = pb[i]
		}
		if x < y {
			return -1
		}
		if x > y {
			return 1
		}
	}
	return 0
}

// AtLeast сообщает, что apiVersion не ниже min.
// Пустая или некорректная apiVersion считается ниже любой известной.
func AtLeast(apiVersion, min string) bool {
	if len(parseComponents(apiVersion)) == 0 {
		return false
	}
	if len(parseComponents(min)) == 0 {
		return true
	}
	return compareVersions(apiVersion, min) >= 0
}

// MinFor возвращает минимальную версию API для возможности.
func MinFor(feature string) (string, bool) {
	v, ok := minAPIVersion[strings.TrimSpace(feature)]
	return v, ok
}

// Supported сообщает, поддерживается ли возможность на данной версии API.
// Для неизвестных возможностей возвращает true: реестр неполный и не
// должен блокировать новые вызовы.
func Supported(apiVersion, feature string) bool {
	min, ok := MinFor(feature)
	if !ok {
		return true
	}
	if strings.TrimSpace(apiVersion) == "" {
		// Версия неизвестна: не блокируем, хост сам вернёт ошибку при вызове.
		return true
	}
	return AtLeast(apiVersion, min)
}

// Features возвращает копию реестра (для тестов и диагностики).
func Features() map[string]string {
	out := make(map[string]string, len(minAPIVersion))
	for k, v := range minAPIVersion {
		out[k] = v
	}
	return out
}
