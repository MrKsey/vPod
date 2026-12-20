// Package ops reserves the mutating operation methods for stages 10+.
// On stage 2 every mutating method is blocked with NOT_IMPLEMENTED.
package ops

import (
	"strings"

	"app.vpod.core/internal/errs"
)

// reservedPrefixes are method prefixes reserved for mutating operations.
var reservedPrefixes = []string{
	"host.op.",
	"host.service.",
	"host.firewall.",
	"host.network.",
	"host.datetime.",
	"host.account.",
	"host.lockdown.",
	"host.option.",
	"host.storage.",
	"host.snmp.",
	"host.patch.",
	"host.logs.",
	"vm.",
	"snapshot.",
}

// IsReserved reports whether the method is a reserved mutating operation.
func IsReserved(method string) bool {
	m := strings.ToLower(strings.TrimSpace(method))
	for _, p := range reservedPrefixes {
		if strings.HasPrefix(m, p) {
			return true
		}
	}
	return false
}

// NotImplemented returns the standard NOT_IMPLEMENTED error for a reserved
// mutating method.
func NotImplemented(method string) error {
	return errs.New(errs.CodeNotImplemented,
		"operation "+method+" is not implemented yet",
		"mutating operations will be available in a later stage and only behind a feature flag; read-only operations are available now",
		false,
		map[string]any{"method": method})
}
