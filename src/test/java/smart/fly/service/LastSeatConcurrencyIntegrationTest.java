package smart.fly.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.jdbc.Sql;

import smart.fly.adult.model.Adult;
import smart.fly.dto.CheckoutRequest;
import smart.fly.exception.BookingException;
import smart.fly.support.AbstractMySqlIntegrationTest;

/**
 * Many customers try to book the last seat at the same moment, on real MySQL. Exactly one may get
 * it; everyone else must be told it is sold out, with nothing of theirs left in the database.
 *
 * <p>Before the seat update was guarded (WHERE Available_Seats >= ?), every customer here would have
 * succeeded and the flight would have ended at -19 seats.
 */
@Sql({ "/db/clean.sql", "/db/seed-flights.sql" })
class LastSeatConcurrencyIntegrationTest extends AbstractMySqlIntegrationTest {

	private static final int CUSTOMERS = 20;
	private static final String BOOKED = "booked";
	private static final String SOLD_OUT = "sold out";

	@Autowired
	private BookingCheckoutService checkoutService;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Test
	void manyCustomersRacingForTheLastSeat_exactlyOneGetsIt() throws Exception {
		// Flight 1 Economy: leave exactly one seat.
		jdbcTemplate.update("UPDATE flight_seats SET Available_Seats = 1 WHERE Flight_ID = 1 AND Seat_Class_ID = 1");

		List<String> outcomes = raceForSeats(CUSTOMERS);

		assertEquals(1, outcomes.stream().filter(BOOKED::equals).count(), "exactly one customer gets the seat");
		assertEquals(CUSTOMERS - 1, outcomes.stream().filter(SOLD_OUT::equals).count(), "everyone else is refused");
		assertEquals(0, economySeatsLeft(), "seats never go below zero");
		assertEquals(1, count("booking"), "losers' bookings are rolled back");
		assertEquals(1, count("passenger"));
		assertEquals(1, count("payment"));
	}

	/**
	 * Starts one thread per customer, holds them all at a starting line, then releases them together
	 * so their checkouts overlap. Returns each customer's outcome. Any exception other than "sold out"
	 * (a deadlock, a timeout) is rethrown and fails the test.
	 */
	private List<String> raceForSeats(int customers) throws Exception {
		ExecutorService threads = Executors.newFixedThreadPool(customers);
		CountDownLatch ready = new CountDownLatch(customers);
		CountDownLatch go = new CountDownLatch(1);
		try {
			List<Future<String>> futures = new ArrayList<>();
			for (int i = 0; i < customers; i++) {
				CheckoutRequest request = oneSeat("Customer " + i);
				futures.add(threads.submit(() -> {
					ready.countDown();
					go.await();
					try {
						checkoutService.checkout(request);
						return BOOKED;
					} catch (BookingException e) {
						return SOLD_OUT;
					}
				}));
			}

			assertTrue(ready.await(10, TimeUnit.SECONDS), "all customers should reach the starting line");
			go.countDown();

			List<String> outcomes = new ArrayList<>();
			for (Future<String> future : futures) {
				outcomes.add(future.get(60, TimeUnit.SECONDS));
			}
			return outcomes;
		} finally {
			threads.shutdownNow();
		}
	}

	private static CheckoutRequest oneSeat(String name) {
		return new CheckoutRequest(1, 1, 1, 1, 0, List.of(new Adult(name, null)), List.of(),
				new CheckoutRequest.PaymentDetails("UPI", null, null, null, null, "test@upi", null));
	}

	private int economySeatsLeft() {
		return jdbcTemplate.queryForObject(
				"SELECT Available_Seats FROM flight_seats WHERE Flight_ID = 1 AND Seat_Class_ID = 1", Integer.class);
	}

	private int count(String table) {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
	}
}
