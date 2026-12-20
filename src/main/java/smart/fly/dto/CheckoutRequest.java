package smart.fly.dto;

import java.util.List;

import smart.fly.adult.model.Adult;
import smart.fly.child.model.Child;

/**
 * Everything needed to turn a chosen flight into a paid booking: what the user picked on the earlier
 * pages (kept in the HTTP session) plus what they typed on the payment page.
 *
 * <p>There is deliberately no price here: the browser does not get a say in what is charged.
 * BookingCheckoutService works the price out from the database.
 */
public record CheckoutRequest(
		int flightId,
		int seatClassId,
		int userId,
		int numberOfAdults,
		int numberOfChildren,
		List<Adult> adults,
		List<Child> children,
		PaymentDetails payment) {

	public int numberOfSeats() {
		return numberOfAdults + numberOfChildren;
	}

	public record PaymentDetails(
			String mode,
			String cardNumber,
			String cardHolderName,
			String expiryDate,
			String cardType,
			String upiId,
			String walletName) {
	}
}
