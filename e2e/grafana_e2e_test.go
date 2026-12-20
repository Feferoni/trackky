//go:build e2e

package e2e

import (
	"encoding/json"
	"fmt"
	"strings"
)

const dsUID = "trackky-sqlite"

// Fixed query range (ms since epoch) covering the seeded December 2026 data: no real clock.
const (
	rangeFromMs = 1764547200000 // 2025-12-01T00:00:00Z
	rangeToMs   = 1798761600000 // 2027-01-01T00:00:00Z
)

type dsResponse struct {
	Message string `json:"message"`
	Results map[string]struct {
		Status int    `json:"status"`
		Error  string `json:"error"`
		Frames []struct {
			Data struct {
				Values [][]any `json:"values"`
			} `json:"data"`
		} `json:"frames"`
	} `json:"results"`
}

func (s *stack) gGet(path string) (httpResp, error) {
	return doReq("GET", s.base+path, nil, nil, "admin", s.gpass)
}

// gQuery runs one Grafana query target through /api/ds/query. The target is a map as found in
// the dashboard JSON (queryText, rawQueryText, queryType, ...).
func (s *stack) gQuery(target map[string]any) (dsResponse, httpResp, error) {
	t := map[string]any{"refId": "A", "datasource": map[string]any{"uid": dsUID, "type": "frser-sqlite-datasource"}}
	for k, v := range target {
		t[k] = v
	}
	body, _ := json.Marshal(map[string]any{
		"queries": []any{t},
		"from":    fmt.Sprint(rangeFromMs),
		"to":      fmt.Sprint(rangeToMs),
	})
	r, err := doReq("POST", s.base+"/api/ds/query", body, map[string]string{"Content-Type": "application/json"}, "admin", s.gpass)
	if err != nil {
		return dsResponse{}, r, err
	}
	var out dsResponse
	if err := json.Unmarshal(r.Body, &out); err != nil {
		return dsResponse{}, r, fmt.Errorf("query response is not JSON: %v: %s", err, r)
	}
	return out, r, nil
}

// gSQL runs plain SQL as a table query.
func (s *stack) gSQL(sql string) (dsResponse, httpResp, error) {
	return s.gQuery(map[string]any{"queryText": sql, "rawQueryText": sql, "queryType": "table"})
}

// gNumber returns the first cell of the first frame as a float64.
func (s *stack) gNumber(sql string) (float64, error) {
	res, r, err := s.gSQL(sql)
	if err != nil {
		return 0, err
	}
	a, ok := res.Results["A"]
	if !ok || a.Error != "" || len(a.Frames) == 0 || len(a.Frames[0].Data.Values) == 0 || len(a.Frames[0].Data.Values[0]) == 0 {
		return 0, fmt.Errorf("no value for %q: %s", sql, r)
	}
	f, ok := a.Frames[0].Data.Values[0][0].(float64)
	if !ok {
		return 0, fmt.Errorf("%q: first cell is %v, not a number", sql, a.Frames[0].Data.Values[0][0])
	}
	return f, nil
}

// dashboardTargets returns every panel query of the provisioned dashboard (rows included), with
// the dashboard variable and the time macros filled in the way Grafana would before sending.
func (s *stack) dashboardTargets() (names []string, targets []map[string]any, err error) {
	r, err := s.gGet("/api/dashboards/uid/trackky")
	if err != nil || r.Code != 200 {
		return nil, nil, fmt.Errorf("dashboard: %v %s", err, r)
	}
	var d struct {
		Dashboard struct {
			Panels []panel `json:"panels"`
		} `json:"dashboard"`
	}
	if err := json.Unmarshal(r.Body, &d); err != nil {
		return nil, nil, err
	}
	ids, err := s.trackerIDs()
	if err != nil {
		return nil, nil, err
	}
	quoted := "'" + strings.Join(ids, "','") + "'"
	var walk func([]panel)
	walk = func(ps []panel) {
		for _, p := range ps {
			for i, tg := range p.Targets {
				for _, key := range []string{"queryText", "rawQueryText"} {
					if q, ok := tg[key].(string); ok {
						q = strings.ReplaceAll(q, "${tracker:singlequote}", quoted)
						q = strings.ReplaceAll(q, "${currency}", "SEK")
						q = strings.ReplaceAll(q, "$__from", fmt.Sprint(rangeFromMs))
						q = strings.ReplaceAll(q, "$__to", fmt.Sprint(rangeToMs))
						tg[key] = q
					}
				}
				names = append(names, fmt.Sprintf("%s [%d]", p.Title, i))
				targets = append(targets, tg)
			}
			walk(p.Panels)
		}
	}
	walk(d.Dashboard.Panels)
	return names, targets, nil
}

type panel struct {
	Title   string           `json:"title"`
	Targets []map[string]any `json:"targets"`
	Panels  []panel          `json:"panels"`
}

func (s *stack) trackerIDs() ([]string, error) {
	res, r, err := s.gSQL("SELECT id FROM trackers WHERE archived = 0 AND deleted = 0")
	if err != nil {
		return nil, err
	}
	a := res.Results["A"]
	if a.Error != "" || len(a.Frames) == 0 || len(a.Frames[0].Data.Values) == 0 {
		return nil, fmt.Errorf("tracker ids: %s", r)
	}
	var ids []string
	for _, v := range a.Frames[0].Data.Values[0] {
		ids = append(ids, fmt.Sprint(v))
	}
	if len(ids) == 0 {
		ids = []string{"none"}
	}
	return ids, nil
}
