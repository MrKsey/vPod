package ops

import (
	"regexp"
	"strings"
	"unicode/utf8"

	"app.vpod.core/internal/errs"
)

var (
	reServiceID  = regexp.MustCompile(`^[A-Za-z0-9._-]{1,64}$`)
	reAccountID  = regexp.MustCompile(`^[A-Za-z0-9._-]{1,32}$`)
	reOptionName = regexp.MustCompile(`^[A-Za-z0-9._/]{1,128}$`)
	reHostName   = regexp.MustCompile(`^[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?$`)
	reDomainName = regexp.MustCompile(`^[A-Za-z0-9]([A-Za-z0-9.-]{0,253}[A-Za-z0-9])?$`)
	reExtraKey   = regexp.MustCompile(`^[A-Za-z0-9._/@-]{1,256}$`)
)

func requireMorID(morID string, what string) (string, error) {
	id := strings.TrimSpace(morID)
	if id == "" {
		return "", errs.New(errs.CodeInternal, what+" morId is empty", "specify the managed object reference like vm-123", false, nil)
	}
	return id, nil
}

func validateServiceID(id string) (string, error) {
	v := strings.TrimSpace(id)
	switch v {
	case "TSM-SSH", "TSM", "ntpd", "snmpd", "hostd", "vpxa", "DCUI":
		return v, nil
	}
	return "", errs.New(errs.CodeInternal, "service id is not allowed: "+v, "allowed: TSM-SSH, TSM, ntpd, snmpd, hostd, vpxa, DCUI", false, nil)
}

func validateRegexID(id, what string, re *regexp.Regexp) (string, error) {
	v := strings.TrimSpace(id)
	if !re.MatchString(v) {
		return "", errs.New(errs.CodeInternal, "invalid "+what, "allowed characters: letters, digits, '.', '_', '-' (1..64)", false, nil)
	}
	return v, nil
}

func validateHostName(name string) (string, error) {
	v := strings.TrimSpace(name)
	if !reHostName.MatchString(v) {
		return "", errs.New(errs.CodeInternal, "invalid host name", "use 1..63 letters, digits and hyphens; the name must not contain dots", false, nil)
	}
	return v, nil
}

func validateDomainName(name string) (string, error) {
	v := strings.TrimSpace(name)
	if !reDomainName.MatchString(v) {
		return "", errs.New(errs.CodeInternal, "invalid domain name", "use a DNS domain name like example.com", false, nil)
	}
	return v, nil
}

func validateExtraKey(k string) error {
	if strings.TrimSpace(k) == "" || strings.TrimSpace(k) != k {
		return errs.New(errs.CodeInternal, "extraConfig key is empty or has surrounding spaces", "use a non-empty key without spaces at the edges", false, nil)
	}
	if len(k) > 256 || !reExtraKey.MatchString(k) {
		return errs.New(errs.CodeInternal, "invalid extraConfig key: "+k, "allowed characters: letters, digits, '.', '_', '/', '@', '-', up to 256 chars", false, nil)
	}
	if strings.HasPrefix(strings.ToLower(k), "vpod.") {
		return errs.New(errs.CodeInternal, "extraConfig key is reserved: "+k, "keys starting with vpod. are reserved by the application", false, nil)
	}
	return nil
}

func validateExtraValue(v string) error {
	if len(v) > 1024 {
		return errs.New(errs.CodeInternal, "extraConfig value is too long", "the value must be at most 1024 characters", false, nil)
	}
	return nil
}

func validateSnapshotName(name string) (string, error) {
	v := strings.TrimSpace(name)
	if v == "" {
		return "", errs.New(errs.CodeInternal, "snapshot name is empty", "provide a snapshot name of 1..100 characters", false, nil)
	}
	if utf8.RuneCountInString(v) > 100 {
		return "", errs.New(errs.CodeInternal, "snapshot name is too long", "the snapshot name must be at most 100 characters", false, nil)
	}
	return v, nil
}
