package service

import (
	"testing"

	"formosa_generated/policy"
)

func TestFlightPolicy(t *testing.T) {
	states := []policy.FlightStatus{
		policy.FlightStatusScheduled, policy.FlightStatusDelayed, policy.FlightStatusDeparted,
		policy.FlightStatusInAir, policy.FlightStatusLanded, policy.FlightStatusCancelled,
	}
	want := []string{"011001", "001001", "000100", "000010", "000000", "000000"}
	for i, from := range states {
		for j, to := range states {
			allowed, err := policy.CanTransition(from, to)
			if err != nil || allowed != (want[i][j] == '1') {
				t.Errorf("%d -> %d returned %v, %v", i, j, allowed, err)
			}
		}
	}
	if _, err := policy.CanTransition(policy.FlightStatus(-1), states[0]); err == nil {
		t.Error("accepted an invalid origin")
	}
	if _, err := policy.CanTransition(states[0], policy.FlightStatus(99)); err == nil {
		t.Error("accepted an invalid destination")
	}
}
