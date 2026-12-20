// Package sensors reads numeric hardware sensors (IPMI) from the host.
package sensors

import (
	"context"
	"fmt"
	"math"

	"github.com/vmware/govmomi/vim25/mo"

	"app.vpod.core/internal/errs"
	"app.vpod.core/internal/session"
)

// Sensor is one entry of sensors.list.
type Sensor struct {
	Id         string   `json:"id"`
	Name       string   `json:"name"`
	SensorType string   `json:"sensorType"`
	Value      *float64 `json:"value"`
	Unit       string   `json:"unit"`
	Status     string   `json:"status"`
}

// ListResult is the data of sensors.list.
type ListResult struct {
	Sensors []Sensor `json:"sensors"`
}

// List returns sensors.list. An empty list is normal for hosts without IPMI
// (for example ESXi 6.7 in a VM): a warning is added in that case.
func List(ctx context.Context, s *session.Session) (*ListResult, []string, error) {
	ref, err := s.HostRefOrErr()
	if err != nil {
		return nil, nil, err
	}
	var hs mo.HostSystem
	if err := s.PC.RetrieveOne(ctx, ref, []string{"runtime.healthSystemRuntime"}, &hs); err != nil {
		return nil, nil, errs.FromError(err)
	}
	out := &ListResult{Sensors: []Sensor{}}
	warnings := []string{}
	hr := hs.Runtime.HealthSystemRuntime
	if hr == nil || hr.SystemHealthInfo == nil || len(hr.SystemHealthInfo.NumericSensorInfo) == 0 {
		warnings = append(warnings, "no sensors found: numericSensorInfo is empty (IPMI is unavailable or not supported by the host)")
		return out, warnings, nil
	}
	for i, n := range hr.SystemHealthInfo.NumericSensorInfo {
		id := n.Id
		if id == "" {
			id = fmt.Sprintf("sensor-%d", i)
		}
		unit := n.BaseUnits
		if n.RateUnits != "" {
			unit = n.BaseUnits + "/" + n.RateUnits
		}
		status := ""
		if n.HealthState != nil {
			if ed := n.HealthState.GetElementDescription(); ed != nil {
				if ed.Label != "" {
					status = ed.Label
				} else {
					status = ed.Key
				}
			}
		}
		val := float64(n.CurrentReading) * math.Pow10(int(n.UnitModifier))
		out.Sensors = append(out.Sensors, Sensor{
			Id:         id,
			Name:       n.Name,
			SensorType: n.SensorType,
			Value:      &val,
			Unit:       unit,
			Status:     status,
		})
	}
	return out, warnings, nil
}
