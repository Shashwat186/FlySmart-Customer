package smart.fly.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import smart.fly.adult.model.Adult;
import smart.fly.booking.search.repository.BookingSearchRepository;
import smart.fly.child.model.Child;
import smart.fly.dto.CheckoutRequest;
import smart.fly.dto.CheckoutResult;
import smart.fly.exception.BookingException;
import smart.fly.flight.details.FlightDetails;

/**
 * Unit test of the checkout steps with a mocked repository. Whether those steps really commit or roll
 * back together needs a database: see BookingCheckoutServiceIntegrationTest.
 */
@ExtendWith(MockitoExtension.class)
class BookingCheckoutServiceTest {

    @Mock
    private BookingSearchRepository repository;

    private BookingCheckoutService service;

    private final int bookingId = 77;
    private final int flightId = 5;
    private final int seatClassId = 1;
    private final int userId = 1;
    private final FlightDetails flightDetails = new FlightDetails();

    @BeforeEach
    void setUp() {
        service = new BookingCheckoutService(repository);
    }

    private CheckoutRequest request(String mode, String cardType) {
        return new CheckoutRequest(flightId, seatClassId, userId, 1, 1,
                List.of(new Adult("Asha", "asha@example.com")), List.of(new Child("Mini", 6)),
                new CheckoutRequest.PaymentDetails(mode, "4111111111111111", "Asha", "12/28", cardType, "asha@upi",
                        "Paytm"));
    }

    // One seat costs 1500 in the database, so the 2 seats in every request cost 3000.
    private void repositorySucceeds() {
        when(repository.findSeatPrice(flightId, seatClassId)).thenReturn(Optional.of(1500.0));
        when(repository.createBooking(flightId, seatClassId, 2, 3000.0, userId, 1, 1)).thenReturn(bookingId);
        when(repository.updateFlightSeats(flightId, seatClassId, 2)).thenReturn(true);
        when(repository.getFlightDetails(flightId)).thenReturn(flightDetails);
    }

    @Test
    void checkout_shouldWriteBookingPassengersPaymentAndSeatsInOrder() {
        // Arrange
        repositorySucceeds();
        when(repository.isRegisteredEmail("asha@example.com")).thenReturn(true);

        // Act
        CheckoutResult result = service.checkout(request("Credit Card", "Credit"));

        // Assert
        InOrder inOrder = inOrder(repository);
        inOrder.verify(repository).createBooking(flightId, seatClassId, 2, 3000.0, userId, 1, 1);
        inOrder.verify(repository).createPassenger(bookingId, "Asha", "asha@example.com", null, true, userId);
        inOrder.verify(repository).createPassenger(bookingId, "Mini", null, 6, false, userId);
        inOrder.verify(repository).createPayment(eq(bookingId), eq("Credit Card"), eq("4111111111111111"),
                eq("Asha"), eq("12/28"), eq("Credit"), startsWith("DUMMY_"), eq("asha@upi"), eq("Paytm"), eq(3000.0));
        inOrder.verify(repository).updateFlightSeats(flightId, seatClassId, 2);
        inOrder.verify(repository).getFlightDetails(flightId);

        assertEquals(bookingId, result.bookingId());
        assertEquals(3000.0, result.totalPrice());
        assertSame(flightDetails, result.flightDetails());
        assertEquals(List.of("Asha", "Mini"), result.passengers().stream().map(p -> p.getName()).toList());
    }

    @Test
    void checkout_shouldMarkAdultUnregistered_whenEmailHasNoAccount() {
        // Arrange
        repositorySucceeds();
        when(repository.isRegisteredEmail("asha@example.com")).thenReturn(false);

        // Act
        service.checkout(request("UPI", null));

        // Assert
        verify(repository).createPassenger(bookingId, "Asha", "asha@example.com", null, false, userId);
    }

    @Test
    void checkout_shouldStoreCardType_forDebitCard() {
        // Arrange
        repositorySucceeds();

        // Act
        service.checkout(request("Debit Card", "Debit"));

        // Assert
        verify(repository).createPayment(anyInt(), eq("Debit Card"), any(), any(), any(), eq("Debit"), anyString(),
                any(), any(), anyDouble());
    }

    @Test
    void checkout_shouldNotStoreCardType_forNonCardPayments() {
        // Arrange
        repositorySucceeds();

        // Act
        service.checkout(request("UPI", "Credit"));

        // Assert
        verify(repository).createPayment(anyInt(), eq("UPI"), any(), any(), any(), isNull(), anyString(), any(),
                any(), anyDouble());
    }

    @Test
    void checkout_shouldThrow_whenFlightDetailsMissing() {
        // Arrange
        when(repository.findSeatPrice(flightId, seatClassId)).thenReturn(Optional.of(1500.0));
        when(repository.createBooking(anyInt(), anyInt(), anyInt(), anyDouble(), anyInt(), anyInt(), anyInt()))
                .thenReturn(bookingId);
        when(repository.updateFlightSeats(flightId, seatClassId, 2)).thenReturn(true);
        when(repository.getFlightDetails(flightId)).thenReturn(null);

        // Act + Assert
        assertThrows(BookingException.class, () -> service.checkout(request("UPI", null)));
    }

    @Test
    void checkout_shouldThrow_whenSeatsAreNoLongerAvailable() {
        // Arrange: someone else took the seats; the guarded UPDATE changes no row
        when(repository.findSeatPrice(flightId, seatClassId)).thenReturn(Optional.of(1500.0));
        when(repository.createBooking(anyInt(), anyInt(), anyInt(), anyDouble(), anyInt(), anyInt(), anyInt()))
                .thenReturn(bookingId);
        when(repository.updateFlightSeats(flightId, seatClassId, 2)).thenReturn(false);

        // Act
        BookingException e = assertThrows(BookingException.class, () -> service.checkout(request("UPI", null)));

        // Assert: stops before the confirmation step (Spring rolls back the earlier writes)
        assertEquals("Not enough seats left in this class", e.getMessage());
        verify(repository, never()).getFlightDetails(anyInt());
    }

    @Test
    void checkout_shouldChargeSeatPriceFromDatabaseTimesSeats() {
        // Arrange
        when(repository.findSeatPrice(flightId, seatClassId)).thenReturn(Optional.of(4999.5));
        when(repository.createBooking(anyInt(), anyInt(), anyInt(), anyDouble(), anyInt(), anyInt(), anyInt()))
                .thenReturn(bookingId);
        when(repository.updateFlightSeats(flightId, seatClassId, 2)).thenReturn(true);
        when(repository.getFlightDetails(flightId)).thenReturn(flightDetails);

        // Act
        CheckoutResult result = service.checkout(request("UPI", null));

        // Assert: 2 seats x 4999.5, on the booking, the payment and the result
        verify(repository).createBooking(flightId, seatClassId, 2, 9999.0, userId, 1, 1);
        verify(repository).createPayment(anyInt(), any(), any(), any(), any(), any(), anyString(), any(), any(),
                eq(9999.0));
        assertEquals(9999.0, result.totalPrice());
    }

    @Test
    void checkout_shouldRejectAndWriteNothing_whenFlightDoesNotSellThatSeatClass() {
        // Arrange
        when(repository.findSeatPrice(flightId, seatClassId)).thenReturn(Optional.empty());

        // Act
        assertThrows(BookingException.class, () -> service.checkout(request("UPI", null)));

        // Assert
        verify(repository).findSeatPrice(flightId, seatClassId);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void checkout_shouldRejectAndWriteNothing_whenNoSeatsRequested() {
        // Arrange
        CheckoutRequest noSeats = new CheckoutRequest(flightId, seatClassId, userId, 0, 0, List.of(), List.of(),
                new CheckoutRequest.PaymentDetails("UPI", null, null, null, null, "asha@upi", null));

        // Act
        assertThrows(BookingException.class, () -> service.checkout(noSeats));

        // Assert
        verifyNoInteractions(repository);
    }
}
