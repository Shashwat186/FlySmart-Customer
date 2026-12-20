package smart.fly.controller;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.ModelAndView;

import jakarta.servlet.http.HttpSession;
import smart.fly.adult.model.Adult;
import smart.fly.child.model.Child;
import smart.fly.dto.CheckoutRequest;
import smart.fly.dto.CheckoutResult;
import smart.fly.exception.BookingException;
import smart.fly.flight.details.FlightDetails;
import smart.fly.service.BookingCheckoutService;

/**
 * Takes the payment form, hands everything to {@link BookingCheckoutService} and picks the page to
 * show. The database work, and the transaction around it, live in the service: by the time
 * {@code checkout} returns, the booking has been committed; if it throws, it has been rolled back.
 */
@Controller
public class PaymentController {
	private static final Logger logger = LoggerFactory.getLogger(PaymentController.class);

	private static final List<String> BOOKING_SESSION_ATTRIBUTES = List.of("flightId", "seatClassId",
			"numberOfAdults", "numberOfChildren", "adults", "children", "totalPrice");

	private final BookingCheckoutService checkoutService;

	public PaymentController(BookingCheckoutService checkoutService) {
		this.checkoutService = checkoutService;
	}

	@PostMapping("/booking/processPayment")
	@SuppressWarnings("unchecked")
	public ModelAndView processPayment(@RequestParam("paymentMode") String paymentMode,
			@RequestParam(value = "cardNumber", required = false) String cardNumber,
			@RequestParam(value = "cardHolderName", required = false) String cardHolderName,
			@RequestParam(value = "expiryDate", required = false) String expiryDate,
			@RequestParam(value = "cardType", required = false) String cardType,
			@RequestParam(value = "upiId", required = false) String upiId,
			@RequestParam(value = "walletName", required = false) String walletName, HttpSession session) {

		CheckoutRequest request = new CheckoutRequest(
				(Integer) session.getAttribute("flightId"),
				(Integer) session.getAttribute("seatClassId"),
				(Integer) session.getAttribute("loggedInUserId"),
				(Integer) session.getAttribute("numberOfAdults"),
				(Integer) session.getAttribute("numberOfChildren"),
				(List<Adult>) session.getAttribute("adults"),
				(List<Child>) session.getAttribute("children"),
				(Double) session.getAttribute("totalPrice"),
				new CheckoutRequest.PaymentDetails(paymentMode, cardNumber, cardHolderName, expiryDate, cardType,
						upiId, walletName));

		CheckoutResult result;
		try {
			result = checkoutService.checkout(request);
		} catch (DataAccessException | BookingException e) {
			// Already rolled back by Spring. The session is kept so the user can try again.
			logger.error("Payment processing failed", e);
			return new ModelAndView("paymentFailed");
		}

		BOOKING_SESSION_ATTRIBUTES.forEach(session::removeAttribute);

		FlightDetails flightDetails = result.flightDetails();
		ModelAndView mv = new ModelAndView("booking/confirm");
		mv.addObject("bookingId", result.bookingId());
		mv.addObject("flightNumber", flightDetails.getFlightNumber());
		mv.addObject("airlineName", flightDetails.getAirlineName());
		mv.addObject("airlineCode", flightDetails.getAirlineCode());
		mv.addObject("departureAirportName", flightDetails.getDepartureAirportName());
		mv.addObject("departureAirportCode", flightDetails.getDepartureAirportCode());
		mv.addObject("arrivalAirportName", flightDetails.getArrivalAirportName());
		mv.addObject("arrivalAirportCode", flightDetails.getArrivalAirportCode());
		mv.addObject("Arrival_Date_Time", flightDetails.getArrivalDateTime());
		mv.addObject("flightStatus", flightDetails.getFlightStatus());
		mv.addObject("seatClassId", request.seatClassId());
		mv.addObject("numberOfSeats", request.numberOfSeats());
		mv.addObject("totalPrice", request.totalPrice());
		mv.addObject("passengers", result.passengers());
		mv.addObject("paymentMode", paymentMode);
		mv.addObject("departure_date", flightDetails.getDepartureDateTime());
		return mv;
	}
}
