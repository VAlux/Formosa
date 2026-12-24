package policy

func canTransition(from, to FlightStatus) bool {
	switch from {
	case FlightStatusScheduled:
		return to == FlightStatusDelayed || to == FlightStatusDeparted || to == FlightStatusCancelled
	case FlightStatusDelayed:
		return to == FlightStatusDeparted || to == FlightStatusCancelled
	case FlightStatusDeparted:
		return to == FlightStatusInAir
	case FlightStatusInAir:
		return to == FlightStatusLanded
	}
	return false
}
