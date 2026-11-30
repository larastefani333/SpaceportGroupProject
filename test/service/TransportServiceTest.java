package service;

import communication.Request;
import communication.Response;
import model.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;


class TransportServiceTest {

    private TransportService service;
    private LocalDateTime tomorrow;

    @BeforeEach
    void setUp() {
        service = new TransportService();
        tomorrow = LocalDateTime.now().plusDays(1);
    }

    private Request addRequest(String id, int capacity, LocalDateTime departure, User user) {
        Map<String, Object> params = Map.of(
                "transportID", id,
                "maxCargoCapacity", capacity,
                "scheduledDeparture", departure);
        return new Request(RequestType.TRANSPORT_CREATED, params, user);
    }

    /**
     * Below tests are for addTransport and validateTransport methods.
     */
    @Test
    void addsValidTransport() {
        Transport transport = new Transport("T1", tomorrow, 100);
        assertTrue(service.addTransport(transport));
        assertSame(transport, service.getTransport("T1"));
    }

    @Test
    void rejectsDuplicateIdCaseInsensitive() {
        assertTrue(service.addTransport(new Transport("T1", tomorrow, 100)));
        assertFalse(service.addTransport(new Transport("t1", tomorrow, 50)));
        assertEquals(1, service.getTransports().size());
    }

    @Test
    void rejectsZeroCapacity() {
        assertFalse(service.addTransport(new Transport("T1", tomorrow, 0)));
        assertTrue(service.getTransports().isEmpty());
    }

    @Test
    void rejectsNegativeCapacity() {
        assertFalse(service.addTransport(new Transport("T1", tomorrow, -5)));
    }

    @Test
    void rejectsDepartureInThePast() {
        assertFalse(service.addTransport(new Transport("T1", LocalDateTime.now().minusMinutes(1), 100)));
    }

    @Test
    void rejectsMissingDeparture() {
        assertFalse(service.addTransport(new Transport("T1", null, 100)));
    }

    @Test
    void rejectsBlankId() {
        assertFalse(service.addTransport(new Transport("   ", tomorrow, 100)));
    }

    @Test
    void rejectsNullTransport() {
        assertFalse(service.addTransport(null));
    }

    @Test
    void rejectsTransportNotInWaitingState() {
        Transport transport = new Transport("T1", tomorrow, 100);
        transport.setState(TransportState.DOCKED);
        assertFalse(service.addTransport(transport));
    }

    /**
     * Below tests are for lookup methods.
     */
    @Test
    void getTransportIgnoresCaseAndWhitespace() {
        Transport transport = new Transport("T1", tomorrow, 100);
        service.addTransport(transport);
        assertSame(transport, service.getTransport("  t1  "));
    }

    @Test
    void getTransportReturnsNullForUnknownOrBlankId() {
        service.addTransport(new Transport("T1", tomorrow, 100));
        assertNull(service.getTransport("T2"));
        assertNull(service.getTransport(""));
        assertNull(service.getTransport(null));
    }

    @Test
    void getTransportsReturnsCopy() {
        service.addTransport(new Transport("T1", tomorrow, 100));
        List<Transport> copy = service.getTransports();
        copy.clear();
        assertEquals(1, service.getTransports().size(), "Changing the returned list must not affect the service");
    }

    @Test
    void getReadyTransportsOnlyReturnsReadyOnes() {
        Transport waiting = new Transport("T1", tomorrow, 100);
        Transport ready = new Transport("T2", tomorrow, 100);
        service.addTransport(waiting);
        service.addTransport(ready);
        ready.setState(TransportState.READY);

        assertEquals(List.of(ready), service.getReadyTransports());
    }

    /**
     * Below tests are for handleRequest method.
     */
    @Test
    void administratorCanAddTransportByRequest() {
        Response response = service.handleRequest(addRequest("T1", 100, tomorrow, new Administrator("a1", "admin")));
        assertTrue(response.isSuccessful(), response.getMessage());
        assertNotNull(service.getTransport("T1"));
    }

    @Test
    void clientCannotAddTransport() {
        Response response = service.handleRequest(addRequest("T1", 100, tomorrow, new Client("c1", "client")));
        assertFalse(response.isSuccessful());
        assertNull(service.getTransport("T1"));
    }

    @Test
    void departureRequestIsAlwaysRejected() {
        service.addTransport(new Transport("T1", tomorrow, 100));
        Request request = new Request(RequestType.TRANSPORT_DEPARTED, Map.of("transportID", "T1"),
                new Administrator("a1", "admin"));
        assertFalse(service.handleRequest(request).isSuccessful());
    }

    @Test
    void requestWithoutTransportIdIsRejected() {
        Request request = new Request(RequestType.TRANSPORT_CREATED,
                Map.of("maxCargoCapacity", 100, "scheduledDeparture", tomorrow),
                new Administrator("a1", "admin"));
        assertFalse(service.handleRequest(request).isSuccessful());
    }

    @Test
    void requestWithNonNumericCapacityIsRejected() {
        Request request = new Request(RequestType.TRANSPORT_CREATED,
                Map.of("transportID", "T1", "maxCargoCapacity", "abc", "scheduledDeparture", tomorrow),
                new Administrator("a1", "admin"));
        assertFalse(service.handleRequest(request).isSuccessful());
        assertNull(service.getTransport("T1"));
    }

    /**
     * Below tests are for concurrency checks.
     */
    @Test
    void concurrentAddsWithSameIdOnlyOneSucceeds() throws InterruptedException {
        boolean[] results = runConcurrently(50,
                i -> service.addTransport(new Transport("T1", tomorrow, 100)));

        assertEquals(1, countSuccesses(results), "Exactly one add should win the duplicate-ID race");
        assertEquals(1, service.getTransports().size());
    }

    @Test
    void concurrentAddsWithDifferentIdsAllSucceed() throws InterruptedException {
        boolean[] results = runConcurrently(100,
                i -> service.addTransport(new Transport("T" + i, tomorrow, 100)));

        assertEquals(100, countSuccesses(results));
        assertEquals(100, service.getTransports().size());
    }

    /**
     * Helper methods for the concurrency tests.
     */
    private interface Task {
        boolean run(int threadNumber);
    }

    private boolean[] runConcurrently(int threadCount, Task task) throws InterruptedException {
        ExecutorService executor = Executors.newFixedThreadPool(threadCount);
        StartGate gate = new StartGate();
        boolean[] results = new boolean[threadCount];
        Throwable[] errors = new Throwable[threadCount];

        for (int i = 0; i < threadCount; i++) {
            int threadNumber = i;
            executor.execute(() -> {
                try {
                    gate.waitUntilOpen();
                    results[threadNumber] = task.run(threadNumber);
                } catch (Throwable t) {
                    errors[threadNumber] = t;
                }
            });
        }

        gate.open();
        executor.shutdown();

        long deadline = System.currentTimeMillis() + 10_000;
        while (!executor.isTerminated()) {
            if (System.currentTimeMillis() > deadline) {
                fail("Threads did not finish within 10 seconds (possible deadlock).");
            }
            Thread.sleep(1);
        }
        for (Throwable error : errors) {
            if (error != null) {
                fail("A thread threw an exception: " + error);
            }
        }
        return results;
    }

    /**
     * Holds every thread back until open() is called, then releases them all at once.
     * Same idea as the readers-writers demo: wait() inside a synchronized method until a condition
     * holds, and notifyAll() to wake the waiting threads when it changes.
     */
    private static class StartGate {
        private boolean open = false;

        synchronized void waitUntilOpen() throws InterruptedException {
            while (!open) {
                wait();
            }
        }

        synchronized void open() {
            open = true;
            notifyAll();
        }
    }

    private int countSuccesses(boolean[] results) {
        int count = 0;
        for (boolean result : results) {
            if (result) {
                count++;
            }
        }
        return count;
    }
}