package smart.fly.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import smart.fly.adult.model.Adult;
import smart.fly.booking.search.repository.BookingSearchRepository;
import smart.fly.child.model.Child;
import smart.fly.dto.CheckoutRequest;
import smart.fly.dto.CheckoutResult;
import smart.fly.exception.BookingException;
import smart.fly.flight.details.FlightDetails;
import smart.fly.support.AbstractMySqlIntegrationTest;

/**
 * Proves checkout is all or nothing against real MySQL: when a step fails partway through, the rows
 * written by the earlier steps are gone too.
 *
 * <p>Each failure test checks the same four things: no booking, no passengers, no payment, and the
 * seat count back where it started.
 */
@Sql({ "/db/clean.sql", "/db/seed-flights.sql" })
class BookingCheckoutServiceIntegrationTest extends AbstractMySqlIntegrationTest {

	// Seed data: flight 1, Economy (seat class 1) has 10 seats left. User 1 is asha@example.com.
	private static final int FLIGHT_ID = 1;
	private static final int ECONOMY = 1;
	private static final int ECONOMY_SEATS_LEFT = 10;

	@Autowired
	private BookingCheckoutService checkoutService;

	@Autowired
	private BookingSearchRepository repository;

	@Autowired
	private JdbcClient jdbcClient;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private PlatformTransactionManager transactionManager;

	@Test
	void checkout_commitsEveryRow_whenAllStepsSucceed() {
		CheckoutResult result = checkoutService.checkout(request("UPI"));

		assertTrue(result.bookingId() > 0);
		assertEquals("SW-101", result.flightDetails().getFlightNumber());
		assertEquals(1, count("booking"));
		assertEquals(3, count("passenger"));
		assertEquals(1, count("payment"));
		assertEquals(ECONOMY_SEATS_LEFT - 3, economySeatsLeft());
	}

	@Test
	void checkout_chargesFlightSeatPriceTimesSeats() {
		// Make this flight's Economy price differ from the generic seat_class price (5000), so the test
		// proves which one is used.
		jdbcTemplate.update("UPDATE flight_seats SET price = 4200 WHERE Flight_ID = 1 AND Seat_Class_ID = 1");

		CheckoutResult result = checkoutService.checkout(request("UPI"));

		assertEquals(12600.0, result.totalPrice()); // 3 seats x 4200
		assertEquals(12600.0, jdbcTemplate.queryForObject("SELECT total_price FROM booking", Double.class));
		assertEquals(12600.0, jdbcTemplate.queryForObject("SELECT Amount FROM payment", Double.class));
	}

	@Test
	void checkout_rejectsSeatClassTheFlightDoesNotSell() {
		// Flight 2 only sells Economy.
		CheckoutRequest business = new CheckoutRequest(2, 2, 1, 1, 0, List.of(new Adult("Asha", "asha@example.com")),
				List.of(), new CheckoutRequest.PaymentDetails("UPI", null, null, null, null, "asha@upi", null));

		assertThrows(BookingException.class, () -> checkoutService.checkout(business));

		assertEquals(0, count("booking"));
		assertEquals(0, count("payment"));
	}

	@Test
	void checkout_rollsBackBookingAndPassengers_whenPaymentInsertFails() {
		// Real failure halfway: the booking and the 3 passengers are inserted, then MySQL rejects the
		// payment because 'Wallet' is not in the payment.Payment_Mode enum.
		assertTrue(AopUtils.isAopProxy(checkoutService), "Spring must wrap the bean for @Transactional to work");

		assertThrows(DataAccessException.class, () -> checkoutService.checkout(request("Wallet")));

		assertNothingWritten();
	}

	@Test
	void checkout_rollsBackEverything_whenFailureComesAfterTheLastWrite() {
		// Forced failure at the latest possible point: booking, passengers, payment AND the seat update
		// have all run when the flight-details lookup blows up.
		BookingSearchRepository failsAfterSeatUpdate = new BookingSearchRepository(jdbcClient) {
			@Override
			public FlightDetails getFlightDetails(int flightId) {
				throw new IllegalStateException("Simulated crash after every write");
			}
		};
		BookingCheckoutService service = withSpringTransactions(new BookingCheckoutService(failsAfterSeatUpdate));

		assertThrows(IllegalStateException.class, () -> service.checkout(request("UPI")));

		assertNothingWritten();
	}

	@Test
	void control_withoutTheTransaction_theSameFailureLeavesHalfABookingBehind() {
		// The same failure as the payment test, but calling the service object directly, without the
		// Spring proxy that starts the transaction. This is how the code behaved before the change,
		// and it shows the tests above would catch it if the transaction ever stopped working.
		BookingCheckoutService noTransaction = new BookingCheckoutService(repository);

		assertThrows(DataAccessException.class, () -> noTransaction.checkout(request("Wallet")));

		assertEquals(1, count("booking"));
		assertEquals(3, count("passenger"));
		assertEquals(0, count("payment"));
	}

	// --- Helpers ---

	/**
	 * Wraps a hand-made service in the same transaction proxy Spring puts around the real bean, so a
	 * test can swap in a repository that fails on purpose without changing the shared Spring context.
	 */
	private BookingCheckoutService withSpringTransactions(BookingCheckoutService target) {
		ProxyFactory factory = new ProxyFactory(target);
		factory.setProxyTargetClass(true);
		factory.addAdvice(new TransactionInterceptor(transactionManager, new AnnotationTransactionAttributeSource()));
		return (BookingCheckoutService) factory.getProxy();
	}

	private static CheckoutRequest request(String paymentMode) {
		return new CheckoutRequest(FLIGHT_ID, ECONOMY, 1, 2, 1,
				List.of(new Adult("Asha", "asha@example.com"), new Adult("Ravi", "ravi@example.com")),
				List.of(new Child("Kiran", 8)),
				new CheckoutRequest.PaymentDetails(paymentMode, null, null, null, null, "asha@upi", "Paytm"));
	}

	private void assertNothingWritten() {
		assertEquals(0, count("booking"), "booking row should be rolled back");
		assertEquals(0, count("passenger"), "passenger rows should be rolled back");
		assertEquals(0, count("payment"), "payment row should be rolled back");
		assertEquals(ECONOMY_SEATS_LEFT, economySeatsLeft(), "seat update should be rolled back");
	}

	private int count(String table) {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
	}

	private int economySeatsLeft() {
		return jdbcTemplate.queryForObject(
				"SELECT Available_Seats FROM flight_seats WHERE Flight_ID = 1 AND Seat_Class_ID = 1", Integer.class);
	}
}
