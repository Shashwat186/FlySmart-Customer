package smart.fly.service;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import smart.fly.adult.model.Adult;
import smart.fly.booking.search.repository.BookingSearchRepository;
import smart.fly.child.model.Child;
import smart.fly.dto.CheckoutRequest;
import smart.fly.dto.CheckoutResult;
import smart.fly.exception.BookingException;
import smart.fly.flight.details.FlightDetails;
import smart.fly.passenger.model.Passenger;

/**
 * Turns a chosen flight into a paid booking, all or nothing.
 *
 * <p>{@link #checkout} writes to four tables: booking, passenger, payment and flight_seats. It is
 * {@code @Transactional}, so Spring opens one database transaction before it starts and every
 * repository call inside it uses that transaction's connection. If any step throws a runtime
 * exception (every Spring {@code DataAccessException} is one), Spring rolls the whole transaction
 * back and none of the rows are kept. Only if the method returns normally does Spring commit.
 */
@Service
public class BookingCheckoutService {

	private final BookingSearchRepository repository;

	public BookingCheckoutService(BookingSearchRepository repository) {
		this.repository = repository;
	}

	@Transactional
	public CheckoutResult checkout(CheckoutRequest request) {
		// 0. Price, worked out here from the database. Never taken from the browser, where anyone can
		// edit it.
		double totalPrice = totalPrice(request.flightId(), request.seatClassId(), request.numberOfSeats());

		// 1. Booking row; its generated ID links everything else.
		int bookingId = repository.createBooking(request.flightId(), request.seatClassId(), request.numberOfSeats(),
				totalPrice, request.userId(), request.numberOfAdults(), request.numberOfChildren());

		// 2. One passenger row per traveller.
		List<Passenger> passengers = new ArrayList<>();
		for (Adult adult : request.adults()) {
			repository.createPassenger(bookingId, adult.getName(), adult.getEmail(), null,
					repository.isRegisteredEmail(adult.getEmail()), request.userId());
			passengers.add(new Passenger(adult.getName(), adult.getEmail()));
		}
		for (Child child : request.children()) {
			repository.createPassenger(bookingId, child.getName(), null, child.getAge(), false, request.userId());
			passengers.add(new Passenger(child.getName(), null, child.getAge()));
		}

		// 3. Payment row. The card type only means something for card payments.
		CheckoutRequest.PaymentDetails payment = request.payment();
		boolean isCard = "Credit Card".equals(payment.mode()) || "Debit Card".equals(payment.mode());
		repository.createPayment(bookingId, payment.mode(), payment.cardNumber(), payment.cardHolderName(),
				payment.expiryDate(), isCard ? payment.cardType() : null, "DUMMY_" + System.currentTimeMillis(),
				payment.upiId(), payment.walletName(), totalPrice);

		// 4. Take the seats out of the inventory. If someone else took them first, the update changes
		// no row; throwing makes Spring roll back steps 1-3, so no booking exists without its seats.
		if (!repository.updateFlightSeats(request.flightId(), request.seatClassId(), request.numberOfSeats())) {
			throw new BookingException("Not enough seats left in this class");
		}

		// 5. Details for the confirmation page. Read inside the transaction so a missing flight also
		// undoes steps 1-4 instead of leaving a booking nobody can see.
		FlightDetails flightDetails = repository.getFlightDetails(request.flightId());
		if (flightDetails == null) {
			throw new BookingException("Flight " + request.flightId() + " not found");
		}

		return new CheckoutResult(bookingId, totalPrice, passengers, flightDetails);
	}

	/** flight_seats.price for this flight and class, times the number of seats. */
	private double totalPrice(int flightId, int seatClassId, int numberOfSeats) {
		if (numberOfSeats < 1) {
			throw new BookingException("A booking needs at least one seat");
		}
		double seatPrice = repository.findSeatPrice(flightId, seatClassId)
				.orElseThrow(() -> new BookingException(
						"Seat class " + seatClassId + " is not sold on flight " + flightId));
		return seatPrice * numberOfSeats;
	}
}
