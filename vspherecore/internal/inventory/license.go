package inventory

import (
	"context"
	"fmt"
	"strings"
	"sync"
	"time"

	"github.com/vmware/govmomi/vim25/mo"
	"github.com/vmware/govmomi/vim25/types"

	"app.vpod.core/internal/compat"
	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/session"
	"app.vpod.core/internal/ssh"
)

const (
	// licenseCacheTTL avoids repeating the SSH license command on every
	// inventory cycle (license.info and caps.detect share the cached result).
	licenseCacheTTL = 15 * time.Minute
	// sshCapsCacheTTL caches the TSM-SSH service/reachability check.
	sshCapsCacheTTL = 5 * time.Minute
)

type licenseCacheEntry struct {
	info     *LicenseInfo
	warnings []string
	at       time.Time
}

type sshCapsCacheEntry struct {
	caps     SSHCaps
	warnings []string
	at       time.Time
}

var (
	cacheMu      sync.Mutex
	licenseCache = map[*session.Session]licenseCacheEntry{}
	sshCapsCache = map[*session.Session]sshCapsCacheEntry{}
	cacheNowFn   = time.Now
)

func cloneLicense(in *LicenseInfo) *LicenseInfo {
	if in == nil {
		return nil
	}
	out := *in
	if in.IsFree != nil {
		v := *in.IsFree
		out.IsFree = &v
	}
	if in.ExpiresAt != nil {
		v := *in.ExpiresAt
		out.ExpiresAt = &v
	}
	out.Keys = append([]string{}, in.Keys...)
	out.Features = append([]LicenseFeature{}, in.Features...)
	return &out
}

// featureFromAny extracts key and label from the "feature" property value.
// SOAP returns a KeyAnyValue ({key, value}); some hosts may return plain text.
func featureFromAny(v any) (LicenseFeature, bool) {
	switch t := v.(type) {
	case types.KeyValue:
		label := strings.TrimSpace(t.Value)
		if label == "" {
			label = strings.TrimSpace(t.Key)
		}
		return LicenseFeature{Key: strings.TrimSpace(t.Key), Label: label}, t.Key != ""
	case *types.KeyValue:
		if t == nil {
			return LicenseFeature{}, false
		}
		return featureFromAny(*t)
	case types.KeyAnyValue:
		label := strings.TrimSpace(fmt.Sprint(t.Value))
		if label == "" || label == "<nil>" {
			label = t.Key
		}
		return LicenseFeature{Key: strings.TrimSpace(t.Key), Label: label}, t.Key != ""
	case *types.KeyAnyValue:
		if t == nil {
			return LicenseFeature{}, false
		}
		return featureFromAny(*t)
	case string:
		f := parseFeatureText(t)
		return f, f.Key != ""
	default:
		s := strings.TrimSpace(fmt.Sprint(v))
		if s == "" || s == "<nil>" {
			return LicenseFeature{}, false
		}
		f := parseFeatureText(s)
		return f, f.Key != ""
	}
}

// parseFeatureText parses `key ("Label")` or a plain feature label.
func parseFeatureText(v string) LicenseFeature {
	v = strings.TrimSpace(v)
	key := v
	label := ""
	if i := strings.Index(v, " ("); i > 0 {
		key = strings.TrimSpace(v[:i])
		rest := strings.TrimSpace(v[i+2:])
		if j := strings.LastIndex(rest, ")"); j >= 0 {
			rest = rest[:j]
		}
		label = strings.Trim(strings.TrimSpace(rest), `"`)
	}
	if label == "" {
		label = key
	}
	return LicenseFeature{Key: key, Label: label}
}

func cachedLicense(s *session.Session) (*LicenseInfo, []string, bool) {
	if s == nil {
		return nil, nil, false
	}
	now := cacheNowFn()
	cacheMu.Lock()
	defer cacheMu.Unlock()
	entry, ok := licenseCache[s]
	if !ok || now.Sub(entry.at) >= licenseCacheTTL {
		delete(licenseCache, s)
		return nil, nil, false
	}
	return cloneLicense(entry.info), append([]string{}, entry.warnings...), true
}

func storeLicenseCache(s *session.Session, info *LicenseInfo, warnings []string) {
	if s == nil || info == nil {
		return
	}
	now := cacheNowFn()
	cacheMu.Lock()
	defer cacheMu.Unlock()
	for k, v := range licenseCache {
		if now.Sub(v.at) >= licenseCacheTTL {
			delete(licenseCache, k)
		}
	}
	licenseCache[s] = licenseCacheEntry{
		info:     cloneLicense(info),
		warnings: append([]string{}, warnings...),
		at:       now,
	}
}

func cachedSSHCaps(s *session.Session) (SSHCaps, []string, bool) {
	if s == nil {
		return SSHCaps{}, nil, false
	}
	now := cacheNowFn()
	cacheMu.Lock()
	defer cacheMu.Unlock()
	entry, ok := sshCapsCache[s]
	if !ok || now.Sub(entry.at) >= sshCapsCacheTTL {
		delete(sshCapsCache, s)
		return SSHCaps{}, nil, false
	}
	return entry.caps, append([]string{}, entry.warnings...), true
}

func storeSSHCapsCache(s *session.Session, caps SSHCaps, warnings []string) {
	if s == nil {
		return
	}
	now := cacheNowFn()
	cacheMu.Lock()
	defer cacheMu.Unlock()
	for k, v := range sshCapsCache {
		if now.Sub(v.at) >= sshCapsCacheTTL {
			delete(sshCapsCache, k)
		}
	}
	sshCapsCache[s] = sshCapsCacheEntry{
		caps:     caps,
		warnings: append([]string{}, warnings...),
		at:       now,
	}
}

// LicenseFeature is one feature entry of the license (key and readable label).
type LicenseFeature struct {
	Key   string `json:"key"`
	Label string `json:"label"`
}

// LicenseInfo is the data of license.info.
type LicenseInfo struct {
	Edition        string           `json:"edition"`
	Name           string           `json:"name"`
	IsFree         *bool            `json:"isFree"`
	ExpiresAt      *int64           `json:"expiresAt"`
	Keys           []string         `json:"keys"`
	ProductName    string           `json:"productName"`
	ProductVersion string           `json:"productVersion"`
	CountDisabled  string           `json:"countDisabled"`
	Features       []LicenseFeature `json:"features"`
	Total          string           `json:"total"`
	Used           string           `json:"used"`
	CostUnit       string           `json:"costUnit"`
	FileVersion    string           `json:"fileVersion"`
	Source         string           `json:"source"`
}

// SSHCaps is the ssh part of caps.detect.
type SSHCaps struct {
	Enabled   bool `json:"enabled"`
	Reachable bool `json:"reachable"`
}

// Caps is the data of caps.detect.
type Caps struct {
	ApiVersion string  `json:"apiVersion"`
	IsFree     *bool   `json:"isFree"`
	Role       string  `json:"role"`
	CanWrite   bool    `json:"canWrite"`
	SSH        SSHCaps `json:"ssh"`
}

// MaskLicenseKey hides a license key, keeping the last 4 characters.
func MaskLicenseKey(key string) string {
	key = strings.TrimSpace(key)
	if key == "" {
		return ""
	}
	clean := strings.NewReplacer("-", "", " ", "").Replace(key)
	if len(clean) <= 4 {
		return "****"
	}
	return "****-****-****-" + clean[len(clean)-4:]
}

func parseExpiration(v any) *int64 {
	switch t := v.(type) {
	case string:
		s := strings.TrimSpace(t)
		if s == "" || strings.EqualFold(s, "never") {
			return nil
		}
		for _, layout := range []string{time.RFC3339, "2006-01-02T15:04:05Z", "2006-01-02 15:04:05"} {
			if tm, err := time.Parse(layout, s); err == nil {
				ms := tm.UnixMilli()
				return &ms
			}
		}
	case int64:
		if t <= 0 {
			return nil
		}
		if t < 1_000_000_000_000 {
			t *= 1000
		}
		return &t
	case int32:
		return parseExpiration(int64(t))
	case float64:
		return parseExpiration(int64(t))
	}
	return nil
}

func isFreeName(s string) bool {
	low := strings.ToLower(s)
	return strings.Contains(low, "hypervisor") || strings.Contains(low, "free")
}

// License returns license.info. First it tries the SOAP LicenseManager, then
// the read-only SSH command "vim-cmd vimsvc/license --show". When neither
// source reports data, isFree is null and a warning is added. A successful
// result is cached per session so caps.detect and license.info do not open a
// new SSH connection on every inventory cycle.
func License(ctx context.Context, s *session.Session) (*LicenseInfo, []string, error) {
	if info, warnings, ok := cachedLicense(s); ok {
		return info, warnings, nil
	}
	info, warnings, err := licenseUncached(ctx, s)
	if err != nil {
		return info, warnings, err
	}
	if info != nil && info.IsFree != nil {
		storeLicenseCache(s, info, warnings)
	}
	return info, warnings, nil
}

func licenseUncached(ctx context.Context, s *session.Session) (*LicenseInfo, []string, error) {
	out := &LicenseInfo{Keys: []string{}, Features: []LicenseFeature{}}
	warnings := []string{}

	// 1) SOAP LicenseManager, one property at a time: on ESXi 6.7 combined
	// reads fail with SystemError, and RetrieveOne must use separate structs
	// for "licenses" and "licensedEdition" (a second call would clear the first).
	soapKnown := false
	if ref := s.Vim.ServiceContent.LicenseManager; ref != nil && ref.Value != "" {
		var licMo mo.LicenseManager
		if err := s.PC.RetrieveOne(ctx, *ref, []string{"licenses"}, &licMo); err != nil {
			if fatalErr(err) {
				return nil, warnings, errs.FromError(err)
			}
		}
		var edMo mo.LicenseManager
		if err := s.PC.RetrieveOne(ctx, *ref, []string{"licensedEdition"}, &edMo); err != nil {
			if fatalErr(err) {
				return nil, warnings, errs.FromError(err)
			}
		}
		if len(licMo.Licenses) > 0 {
			soapKnown = true
			li := licMo.Licenses[0]
			out.Edition = li.EditionKey
			if out.Edition == "" {
				out.Edition = edMo.LicensedEdition
			}
			out.Name = li.Name
			out.Total = fmt.Sprintf("%d", li.Total)
			out.Used = fmt.Sprintf("%d", li.Used)
			out.CostUnit = li.CostUnit
			free := isFreeName(li.EditionKey + " " + li.Name + " " + edMo.LicensedEdition)
			out.IsFree = &free
			for _, kv := range li.Properties {
				switch strings.ToLower(strings.TrimSpace(kv.Key)) {
				case "expirationdate":
					out.ExpiresAt = parseExpiration(kv.Value)
				case "productname":
					if kv.Value != nil {
						out.ProductName = strings.TrimSpace(fmt.Sprint(kv.Value))
					}
				case "productversion":
					if kv.Value != nil {
						out.ProductVersion = strings.TrimSpace(fmt.Sprint(kv.Value))
					}
				case "count_disabled":
					if kv.Value != nil {
						out.CountDisabled = strings.TrimSpace(fmt.Sprint(kv.Value))
					}
				case "fileversion":
					if kv.Value != nil {
						out.FileVersion = strings.TrimSpace(fmt.Sprint(kv.Value))
					}
				case "feature":
					if f, ok := featureFromAny(kv.Value); ok {
						out.Features = append(out.Features, f)
					}
				}
			}
			if li.LicenseKey != "" {
				out.Keys = append(out.Keys, MaskLicenseKey(li.LicenseKey))
			}
			out.Source = "soap"
		} else if edMo.LicensedEdition != "" {
			soapKnown = true
			out.Edition = edMo.LicensedEdition
			free := isFreeName(edMo.LicensedEdition)
			out.IsFree = &free
			out.Source = "soap"
		}
		// Evaluation-данные на ESXi 6.7 присутствуют, но не описывают
		// установленную лицензию: источником считаем только licenses или
		// licensedEdition, иначе идём в SSH-fallback.
	}

	// 2) SSH fallback: read-only vim-cmd vimsvc/license --show.
	if !soapKnown {
		info, sw, err := ssh.LicenseSSH(ctx, s)
		warnings = append(warnings, sw...)
		if err != nil {
			code := errs.CodeOf(err)
			if code == errs.CodeCancelled || code == errs.CodeTimeout {
				return nil, warnings, err
			}
			warnings = append(warnings, fmt.Sprintf("license.info: SOAP LicenseManager is empty, SSH source is unavailable (%s)", code))
			return out, warnings, nil
		}
		out.Edition = info.VmodlKey
		out.Name = info.Name
		free := info.IsFree
		out.IsFree = &free
		out.Total = info.Total
		out.Used = info.Used
		out.CostUnit = info.Unit
		out.ProductName = info.ProductName
		out.ProductVersion = info.ProductVersion
		out.CountDisabled = info.CountDisabled
		out.FileVersion = info.FileVersion
		out.Features = make([]LicenseFeature, 0, len(info.Features))
		for _, f := range info.Features {
			out.Features = append(out.Features, LicenseFeature{Key: f.Key, Label: f.Label})
		}
		out.Source = "ssh"
		warnings = append(warnings, "license source: SSH vim-cmd vimsvc/license --show (SOAP LicenseManager is empty)")
	}

	if out.IsFree == nil {
		warnings = append(warnings, "license status is unknown: isFree=null")
	}
	return out, warnings, nil
}

func isAdminRole(role string) bool {
	r := strings.ToLower(strings.TrimSpace(role))
	return r == "admin" || r == "administrator"
}

// CapsDetect returns caps.detect. canWrite is conservative: it is true only
// when the license is known to be non-free and the user role is Admin.
func CapsDetect(ctx context.Context, s *session.Session) (*Caps, []string, error) {
	warnings := []string{}
	lic, lw, err := License(ctx, s)
	if err != nil {
		return nil, warnings, err
	}
	warnings = append(warnings, lw...)

	sshCaps, sw, ok := cachedSSHCaps(s)
	if !ok {
		enabled, reachable, qw := ssh.QuickStatus(ctx, s)
		sshCaps = SSHCaps{Enabled: enabled, Reachable: reachable}
		sw = qw
		storeSSHCapsCache(s, sshCaps, sw)
	}
	warnings = append(warnings, sw...)

	out := &Caps{
		ApiVersion: s.ApiVersion,
		IsFree:     lic.IsFree,
		Role:       s.Role,
		SSH:        sshCaps,
	}
	if s.ApiVersion != "" && !compat.Supported(s.ApiVersion, "HostCertificateManager") {
		warnings = append(warnings, "host certificate management requires API 7.0+ (host API "+s.ApiVersion+"); use the Host Client")
	}
	if lic.IsFree == nil {
		out.CanWrite = false
		warnings = append(warnings, "canWrite=false: license status is unknown")
	} else {
		out.CanWrite = !*lic.IsFree && isAdminRole(s.Role)
		if !out.CanWrite {
			if *lic.IsFree {
				warnings = append(warnings, "canWrite=false: free license (read-only)")
			} else if !isAdminRole(s.Role) {
				warnings = append(warnings, "canWrite=false: role "+s.Role+" is not Administrator")
			}
		}
	}
	return out, warnings, nil
}

// Убеждаемся, что types используется в этом файле (для будущих проверок свойств).
var _ = types.LicenseManagerLicenseInfo{}
