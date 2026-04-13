### power(voltage: double, current: double) -> watts: double
Computes electrical power in watts using Ohm's law: P = V × I.

#### Tests

##### example 1
expect power(voltage=220.0, current=5.0) == 1100.0

##### example 2
expect power(voltage=12.0, current=2.0) == 24.0

---

### energy(powerWatts: double, hours: double) -> kwh: double
Converts power and duration to energy consumption in kilowatt-hours: E = P × h ÷ 1000.

#### Tests

##### example 1
expect energy(powerWatts=1000.0, hours=5.0) == 5.0

##### example 2
expect energy(powerWatts=500.0, hours=4.0) == 2.0

---

### cost(energyKwh: double, pricePerKwh: double) -> total: double
Calculates the total electricity bill: cost = kWh × price per kWh.

#### Tests

##### example 1
expect cost(energyKwh=5.0, pricePerKwh=0.2) == 1.0

##### example 2
expect cost(energyKwh=10.0, pricePerKwh=0.3) == 3.0

---

### Flow: Main(voltage: double, current: double, hours: double, pricePerKwh: double) -> totalCost: double
watts     = power(voltage, current)
kwh       = energy(watts, hours)
totalCost = cost(kwh, pricePerKwh)
