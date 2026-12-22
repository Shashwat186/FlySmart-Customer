package smart.fly.booking.search.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import smart.fly.flight.details.FlightDetails;

/**
 * The SQL behind checkout (see BookingCheckoutService).
 *
 * <p>Every method goes through Spring's {@link JdbcClient}, never {@code dataSource.getConnection()}.
 * JdbcClient asks Spring for the connection, so when a caller has started a transaction (with
 * {@code @Transactional}) all of these statements run on that one connection and commit or roll back
 * together. Without a transaction, each statement commits on its own, as before.
 */
@Repository
public class BookingSearchRepository {

	private final JdbcClient jdbcClient;

	public BookingSearchRepository(JdbcClient jdbcClient) {
		this.jdbcClient = jdbcClient;
	}

	/** Price of one seat in this class on this flight, or empty if the flight does not sell that class. */
	public Optional<Double> findSeatPrice(int flightId, int seatClassId) {
		return jdbcClient.sql("SELECT price FROM flight_seats WHERE Flight_ID = ? AND Seat_Class_ID = ?")
				.params(flightId, seatClassId)
				.query(Double.class)
				.optional();
	}

	public int createBooking(int flightId, int seatClassId, int numberOfSeats, double totalPrice, int userId,
			int numberOfAdults, int numberOfChildren) {
		KeyHolder keyHolder = new GeneratedKeyHolder();
		jdbcClient.sql("INSERT INTO booking (Flight_ID, Seat_Class_ID, Booking_Date_Time, Number_of_Seats, "
				+ "total_price, User_ID, number_of_adults, number_of_children) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
				.params(flightId, seatClassId, Timestamp.valueOf(LocalDateTime.now()), numberOfSeats, totalPrice,
						userId, numberOfAdults, numberOfChildren)
				.update(keyHolder);

		Number key = keyHolder.getKey();
		if (key == null) {
			throw new IllegalStateException("Creating booking failed, no ID obtained.");
		}
		return key.intValue();
	}

	/** True if a user account exists with this email. */
	public boolean isRegisteredEmail(String email) {
		if (email == null) {
			return false;
		}
		return jdbcClient.sql("SELECT COUNT(*) FROM user WHERE email = ?").param(email).query(Integer.class)
				.single() > 0;
	}

	public void createPassenger(int bookingId, String name, String email, Integer age, boolean isRegistered,
			int linkRegId) {
		jdbcClient.sql("INSERT INTO passenger (Booking_ID, name, email, age, Is_Registered, Link_Reg_ID) "
				+ "VALUES (?, ?, ?, ?, ?, ?)")
				.params(bookingId, name, email, age, isRegistered, linkRegId)
				.update();
	}

	public void createPayment(int bookingId, String paymentMode, String cardNumber, String cardHolderName,
			String expiryDate, String cardType, String transactionId, String upiId, String walletName,
			double amount) {
		jdbcClient.sql("INSERT INTO payment (Booking_ID, Payment_Mode, card_number, card_holder_name, "
				+ "expiry_date, Card_Type, Transaction_ID, upi_id, Wallet_Name, Amount, Payment_Date_Time) "
				+ "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
				.params(bookingId, paymentMode, cardNumber, cardHolderName, expiryDate, cardType, transactionId,
						upiId, walletName, amount, Timestamp.valueOf(LocalDateTime.now()))
				.update();
	}

	/**
	 * Takes seats out of the inventory, but only if enough are left. Check and decrement happen in one
	 * statement: MySQL locks the row, re-reads the latest Available_Seats and only then applies the
	 * WHERE, so two bookings racing for the last seat cannot both succeed.
	 *
	 * @return true if the seats were taken, false if there were not enough (nothing was changed)
	 */
	public boolean updateFlightSeats(int flightId, int seatClassId, int numberOfSeats) {
		int rowsUpdated = jdbcClient.sql("UPDATE flight_seats SET Available_Seats = Available_Seats - ? "
				+ "WHERE Flight_ID = ? AND Seat_Class_ID = ? AND Available_Seats >= ?")
				.params(numberOfSeats, flightId, seatClassId, numberOfSeats)
				.update();
		return rowsUpdated > 0;
	}

	/** Flight, airline and airport names for the confirmation page, or null if the flight does not exist. */
	public FlightDetails getFlightDetails(int flightId) {
		return jdbcClient.sql("""
				SELECT f.flight_number,
				       al.name AS airline_name, al.code AS airline_code,
				       da.name AS departure_airport_name, da.code AS departure_airport_code,
				       aa.name AS arrival_airport_name, aa.code AS arrival_airport_code,
				       f.Departure_Date_Time, f.Arrival_Date_Time, f.Status
				FROM flight f
				JOIN airline al ON f.Airline_ID = al.Airline_ID
				JOIN airport da ON f.Departure_Airport_ID = da.Airport_ID
				JOIN airport aa ON f.Arrival_Airport_ID = aa.Airport_ID
				WHERE f.flight_Id = ?""")
				.param(flightId)
				.query(BookingSearchRepository::mapFlightDetails)
				.optional()
				.orElse(null);
	}

	private static FlightDetails mapFlightDetails(ResultSet rs, int rowNum) throws SQLException {
		FlightDetails flightDetails = new FlightDetails();
		flightDetails.setFlightNumber(rs.getString("flight_number"));
		flightDetails.setAirlineName(rs.getString("airline_name"));
		flightDetails.setAirlineCode(rs.getString("airline_code"));
		flightDetails.setDepartureAirportName(rs.getString("departure_airport_name"));
		flightDetails.setDepartureAirportCode(rs.getString("departure_airport_code"));
		flightDetails.setArrivalAirportName(rs.getString("arrival_airport_name"));
		flightDetails.setArrivalAirportCode(rs.getString("arrival_airport_code"));
		flightDetails.setDepartureDateTime(rs.getString("Departure_Date_Time"));
		flightDetails.setArrivalDateTime(rs.getString("Arrival_Date_Time"));
		flightDetails.setFlightStatus(rs.getString("Status"));
		return flightDetails;
	}
}
