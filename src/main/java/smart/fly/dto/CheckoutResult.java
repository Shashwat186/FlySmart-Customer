package smart.fly.dto;

import java.util.List;

import smart.fly.flight.details.FlightDetails;
import smart.fly.passenger.model.Passenger;

/** What the confirmation page shows once checkout has committed, including the price actually charged. */
public record CheckoutResult(int bookingId, double totalPrice, List<Passenger> passengers,
		FlightDetails flightDetails) {
}
