## Why the change was required

Booking a ticket is five database steps:

1. `INSERT booking`
2. `INSERT passenger` (one per traveller)
3. `INSERT payment`
4. `UPDATE flight_seats` (reduce available seats)
5. `SELECT` flight details for the confirmation page

These must succeed together or not at all. If the payment fails, the booking and passengers must not stay in the database. If they do, the customer has an unpaid booking, sees "Payment failed", retries, and ends up with two bookings.

That is what was happening: a failed payment left **1 booking and 3 passengers** behind.

### Why the old rollback didn't work

The controller did open a transaction and call `rollback()` on failure:

```java
connection = dataSource.getConnection();      // connection A
connection.setAutoCommit(false);              // BEGIN on A
bookingRepository.createBooking(...);
bookingRepository.createPassenger(...);
bookingRepository.createPayment(...);         // fails
connection.rollback();                        // ROLLBACK on A
```

But every repository method took its **own** connection:

```java
connection = dataSource.getConnection();      // a NEW connection every time
```

A transaction lives on one connection. The repository's connections were new ones in auto-commit mode, so each insert was saved immediately. Connection A never ran a single statement, so its rollback had nothing to undo.

```mermaid
sequenceDiagram
    participant C as PaymentController
    participant A as Connection A
    participant R as Repository
    participant P as Pool

    C->>A: BEGIN
    C->>R: createBooking()
    R->>P: new connection B
    Note over P: INSERT booking, auto-committed
    C->>R: createPassenger() x3
    R->>P: new connections C, D, E
    Note over P: INSERT passenger, auto-committed
    C->>R: createPayment()
    R->>P: new connection F
    Note over P: INSERT payment fails
    C->>A: ROLLBACK
    Note over A: nothing to undo
```

---

## How the change was made

The goal: all five steps run on **one** connection, inside **one** transaction.

### 1. Repository: raw JDBC → `JdbcClient`

`BookingSearchRepository` no longer calls `dataSource.getConnection()`. It uses Spring's `JdbcClient`.

Before:

```java
public void createPassenger(...) throws SQLException {
    Connection connection = null;
    PreparedStatement pstmt = null;
    try {
        connection = dataSource.getConnection();   // its own connection
        pstmt = connection.prepareStatement("INSERT INTO passenger ...");
        pstmt.setInt(1, bookingId);
        ...
        pstmt.executeUpdate();                     // saved immediately
    } finally {
        // close pstmt and connection
    }
}
```

After:

```java
public void createPassenger(int bookingId, String name, String email, Integer age,
                            boolean isRegistered, int linkRegId) {
    jdbcClient.sql("INSERT INTO passenger (Booking_ID, name, email, age, Is_Registered, Link_Reg_ID) "
                 + "VALUES (?, ?, ?, ?, ?, ?)")
              .params(bookingId, name, email, age, isRegistered, linkRegId)
              .update();
}
```

Why this matters: `JdbcClient` first checks whether a transaction is already open on the current thread. If one is, it uses that transaction's connection instead of taking a new one.

It also changes the exception type. `JdbcClient` throws Spring's `DataAccessException`, which is **unchecked**. Spring rolls back on unchecked exceptions by default; on a checked `SQLException` it would have committed.

Two smaller changes in the repository:
- Added `isRegisteredEmail(email)`, replacing the controller's own connection code for this check.
- Removed `verifyBookingExists()`, which ran a query and never used the result.

### 2. New service with `@Transactional`

The five steps moved out of the controller into `BookingCheckoutService.checkout()`:

```java
@Service
public class BookingCheckoutService {

    @Transactional
    public CheckoutResult checkout(CheckoutRequest request) {
        int bookingId = repository.createBooking(...);            // 1
        for (Adult adult : request.adults())                      // 2
            repository.createPassenger(bookingId, ...);
        for (Child child : request.children())
            repository.createPassenger(bookingId, ...);
        repository.createPayment(bookingId, ...);                 // 3
        repository.updateFlightSeats(...);                        // 4
        FlightDetails details = repository.getFlightDetails(...); // 5
        if (details == null) throw new BookingException("Flight not found");
        return new CheckoutResult(bookingId, passengers, details);
    }
}
```

Spring wraps this class in a proxy. When the controller calls `checkout()`, the proxy:

1. takes one connection and starts a transaction (`autoCommit = false`)
2. binds that connection to the current thread
3. runs `checkout()`; every `JdbcClient` call inside it finds and uses that connection
4. **commits** if the method returns normally, or **rolls back** if it throws

```mermaid
sequenceDiagram
    participant C as PaymentController
    participant S as Spring proxy
    participant T as BookingCheckoutService
    participant R as Repository
    participant A as Connection A

    C->>S: checkout(request)
    S->>A: BEGIN
    S->>T: checkout(request)
    T->>R: createBooking()
    R->>A: INSERT booking
    T->>R: createPassenger() x3
    R->>A: INSERT passenger
    T->>R: createPayment()
    R->>A: INSERT payment fails
    T-->>S: DataAccessException
    S->>A: ROLLBACK, all rows undone
    S-->>C: exception
    C->>C: show paymentFailed
```

Both parts are needed. `@Transactional` with the old repository would open a transaction that the repository ignores. `JdbcClient` without `@Transactional` has no transaction to join, so each statement auto-commits.

### 3. Controller only handles the web request

`PaymentController` no longer opens connections or calls `commit()`/`rollback()`. It builds a `CheckoutRequest` from the session and the form, calls the service, and picks the page:

```java
try {
    result = checkoutService.checkout(request);   // already committed if this returns
} catch (DataAccessException | BookingException e) {
    return new ModelAndView("paymentFailed");     // already rolled back; session kept for retry
}
```

`CheckoutRequest` and `CheckoutResult` are two small records that carry data in and out of the service, so the service never touches the HTTP session.

### 4. Test that forces a failure halfway

`BookingCheckoutServiceIntegrationTest` runs against real MySQL (Testcontainers):

- **Payment fails partway:** paying with `'Wallet'`, which the `Payment_Mode` column rejects. The booking and passengers are already written when it fails. The test checks there are 0 bookings, 0 passengers, 0 payments, and the seat count is unchanged.
- **Failure after every write:** a repository that throws at the last step, after the seat update. Same check: nothing kept.
- **Control test:** the same failure without the transaction. The half-written booking stays, which proves the tests above depend on the transaction.

The old test `knownBug_failedPaymentLeavesHalfABookingBehind` was renamed `failedPayment_rollsBackTheWholeBooking` and now expects nothing to be saved.

All 196 tests pass.
