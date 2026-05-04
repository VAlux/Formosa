func envGet(name string) EnvGetResult {
  value, found := os.LookupEnv(name)
  return EnvGetResult{Found: found, Value: value}
}

func envHas(name string) bool {
  _, found := os.LookupEnv(name)
  return found
}

func envSet(name string, value string) bool {
  return os.Setenv(name, value) == nil
}

func envUnset(name string) bool {
  return os.Unsetenv(name) == nil
}
