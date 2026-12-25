import "fmt"

func rallyCall(rally int32, lead int32, matchPoint bool) string {
	switch {
	case matchPoint && rally < 4:
		return "Match point!"
	case rally >= 20:
		return fmt.Sprintf("Unbelievable! %d hits", rally)
	case rally >= 10:
		return fmt.Sprintf("What a rally! %d hits", rally)
	case rally >= 4:
		return fmt.Sprintf("%d hits", rally)
	case lead >= 3:
		return "You are running away with it"
	case lead <= -3:
		return "The computer is pulling ahead"
	default:
		return ""
	}
}
