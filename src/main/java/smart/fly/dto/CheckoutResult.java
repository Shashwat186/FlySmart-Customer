package smart.fly.dto;

import java.util.List;

import smart.fly.flight.details.FlightDetails;
import smart.fly.passenger.model.Passenger;

/** What the confirmation page shows once checkout has committed. */
public record CheckoutResult(int bookingId, List<Passenger> passengers, FlightDetails flightDetails) {
}
