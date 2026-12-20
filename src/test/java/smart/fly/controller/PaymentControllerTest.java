package smart.fly.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.servlet.ModelAndView;

import smart.fly.adult.model.Adult;
import smart.fly.child.model.Child;
import smart.fly.dto.CheckoutRequest;
import smart.fly.dto.CheckoutResult;
import smart.fly.exception.BookingException;
import smart.fly.flight.details.FlightDetails;
import smart.fly.passenger.model.Passenger;
import smart.fly.service.BookingCheckoutService;

@ExtendWith(MockitoExtension.class)
class PaymentControllerTest {

    private static final List<String> BOOKING_ATTRIBUTES = List.of("flightId", "seatClassId", "numberOfAdults",
            "numberOfChildren", "adults", "children", "totalPrice");

    @Mock
    private BookingCheckoutService checkoutService;

    private PaymentController paymentController;
    private MockHttpSession session;

    private final int bookingId = 77;
    private final int flightId = 5;
    private final int seatClassId = 1;
    private final int userId = 1;

    @BeforeEach
    void setUp() {
        paymentController = new PaymentController(checkoutService);

        session = new MockHttpSession();
        session.setAttribute("flightId", flightId);
        session.setAttribute("seatClassId", seatClassId);
        session.setAttribute("numberOfAdults", 1);
        session.setAttribute("numberOfChildren", 1);
        session.setAttribute("adults", List.of(new Adult("Asha", "asha@example.com")));
        session.setAttribute("children", List.of(new Child("Mini", 6)));
        session.setAttribute("totalPrice", 3000.0);
        session.setAttribute("loggedInUserId", userId);
    }

    private ModelAndView pay(String mode, String cardType) {
        return paymentController.processPayment(mode, "4111111111111111", "Asha", "12/28", cardType, "asha@upi",
                "Paytm", session);
    }

    private void checkoutSucceeds() {
        FlightDetails flightDetails = new FlightDetails();
        flightDetails.setFlightNumber("AI101");
        flightDetails.setAirlineName("Air India");
        flightDetails.setDepartureAirportCode("DEL");
        flightDetails.setArrivalAirportCode("BOM");
        flightDetails.setDepartureDateTime("2026-11-01 10:00");
        List<Passenger> passengers = List.of(new Passenger("Asha", "asha@example.com"), new Passenger("Mini", null, 6));
        when(checkoutService.checkout(any())).thenReturn(new CheckoutResult(bookingId, passengers, flightDetails));
    }

    @Test
    void processPayment_shouldPassSessionAndFormDataToCheckout() {
        // Arrange
        checkoutSucceeds();

        // Act
        pay("Credit Card", "VISA");

        // Assert
        ArgumentCaptor<CheckoutRequest> captor = ArgumentCaptor.forClass(CheckoutRequest.class);
        verify(checkoutService).checkout(captor.capture());
        CheckoutRequest request = captor.getValue();
        assertEquals(flightId, request.flightId());
        assertEquals(seatClassId, request.seatClassId());
        assertEquals(userId, request.userId());
        assertEquals(1, request.numberOfAdults());
        assertEquals(1, request.numberOfChildren());
        assertEquals("Asha", request.adults().get(0).getName());
        assertEquals("Mini", request.children().get(0).getName());
        assertEquals(3000.0, request.totalPrice());
        assertEquals(new CheckoutRequest.PaymentDetails("Credit Card", "4111111111111111", "Asha", "12/28", "VISA",
                "asha@upi", "Paytm"), request.payment());
    }

    @Test
    void processPayment_shouldReturnConfirmationViewWithBookingDetails() {
        // Arrange
        checkoutSucceeds();

        // Act
        ModelAndView mv = pay("Credit Card", "VISA");

        // Assert
        assertEquals("booking/confirm", mv.getViewName());
        assertEquals(bookingId, mv.getModel().get("bookingId"));
        assertEquals("AI101", mv.getModel().get("flightNumber"));
        assertEquals("Air India", mv.getModel().get("airlineName"));
        assertEquals("DEL", mv.getModel().get("departureAirportCode"));
        assertEquals("BOM", mv.getModel().get("arrivalAirportCode"));
        assertEquals("2026-11-01 10:00", mv.getModel().get("departure_date"));
        assertEquals(2, mv.getModel().get("numberOfSeats"));
        assertEquals(3000.0, mv.getModel().get("totalPrice"));
        assertEquals("Credit Card", mv.getModel().get("paymentMode"));

        @SuppressWarnings("unchecked")
        List<Passenger> passengers = (List<Passenger>) mv.getModel().get("passengers");
        assertEquals(2, passengers.size());
        assertEquals("Mini", passengers.get(1).getName());
    }

    @Test
    void processPayment_shouldClearBookingDataFromSession_whenSuccessful() {
        // Arrange
        checkoutSucceeds();

        // Act
        pay("Credit Card", "VISA");

        // Assert
        for (String attr : BOOKING_ATTRIBUTES) {
            assertNull(session.getAttribute(attr), attr + " should be removed from session");
        }
        assertEquals(userId, session.getAttribute("loggedInUserId"));
    }

    @Test
    void processPayment_shouldShowFailureAndKeepSession_whenDatabaseFails() {
        // Arrange
        when(checkoutService.checkout(any())).thenThrow(new DataIntegrityViolationException("insert failed"));

        // Act
        ModelAndView mv = pay("Credit Card", "VISA");

        // Assert
        assertEquals("paymentFailed", mv.getViewName());
        for (String attr : BOOKING_ATTRIBUTES) {
            assertNotNull(session.getAttribute(attr), attr + " should be kept so the user can retry");
        }
    }

    @Test
    void processPayment_shouldShowFailure_whenFlightNotFound() {
        // Arrange
        when(checkoutService.checkout(any())).thenThrow(new BookingException("Flight 5 not found"));

        // Act
        ModelAndView mv = pay("UPI", null);

        // Assert
        assertEquals("paymentFailed", mv.getViewName());
    }
}
