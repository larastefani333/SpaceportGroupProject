package service;

import communication.Request;
import communication.Response;
import model.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class DockingServiceTest {

    private TransportService transportService;
    private DockingService dockingService;

    @BeforeEach
    void setUp() {
        transportService = new TransportService();
        dockingService = new DockingService(transportService);
    }

    /**
     * Helper methods to build test data.
     */
    private DockingBay bay(String id) {
        DockingBay bay = new DockingBay(id);
        assertTrue(dockingService.addBay(bay));
        return bay;
    }

    private Transport waitingTransport(String id) {
        Transport transport = new Transport(id, LocalDateTime.now().plusDays(1), 100);
        assertTrue(transportService.addTransport(transport));
        return transport;
    }

    private Transport dockedTransport(String id, DockingBay bay) {
        Transport transport = waitingTransport(id);
        assertTrue(dockingService.assignBay(transport, bay));
        return transport;
    }

    /**
     * A READY transport whose departure time has already passed, so it is due to depart.
     */
    private Transport readyToDepartTransport(String id, DockingBay bay) {
        Transport transport = dockedTransport(id, bay);
        transport.setState(TransportState.READY);
        transport.setScheduledDeparture(LocalDateTime.now().minusSeconds(1));
        return transport;
    }

    /**
     * Checks the transport and bay point at each other and the bay is OCCUPIED.
     */
    private void assertLinked(Transport transport, DockingBay bay) {
        assertSame(bay, transport.getDockingBay(), transport.getTransportID() + " should be in bay " + bay.getBayID());
        assertSame(transport, bay.getAssignedTransport(), "Bay " + bay.getBayID() + " should hold " + transport.getTransportID());
        assertEquals(DockingBayStatus.OCCUPIED, bay.getStatus());
    }

    private void assertEmptyAndAvailable(DockingBay bay) {
        assertNull(bay.getAssignedTransport(), "Bay " + bay.getBayID() + " should be empty");
        assertEquals(DockingBayStatus.AVAILABLE, bay.getStatus());
    }

    /**
     * Below tests are for adding and finding bays.
     */
    @Test
    void addBayRejectsDuplicateIdIgnoringCase() {
        bay("B1");
        assertFalse(dockingService.addBay(new DockingBay("b1")));
        assertEquals(1, dockingService.getBays().size());
    }

    @Test
    void addBayRejectsBlankId() {
        assertFalse(dockingService.addBay(new DockingBay(" ")));
        assertFalse(dockingService.addBay(null));
    }

    /**
     * Below tests are for allocating bays.
     */
    @Test
    void assignBayDocksWaitingTransport() {
        DockingBay bay = bay("B1");
        Transport transport = waitingTransport("T1");

        assertTrue(dockingService.assignBay(transport, bay));

        assertEquals(TransportState.DOCKED, transport.getState());
        assertLinked(transport, bay);
    }

    @Test
    void assignBayRejectsTransportThatIsNotWaiting() {
        DockingBay bay1 = bay("B1");
        DockingBay bay2 = bay("B2");
        Transport transport = dockedTransport("T1", bay1);

        assertFalse(dockingService.assignBay(transport, bay2));

        assertLinked(transport, bay1);
        assertEmptyAndAvailable(bay2);
    }

    @Test
    void assignBayRejectsOccupiedBay() {
        DockingBay bay = bay("B1");
        Transport first = dockedTransport("T1", bay);
        Transport second = waitingTransport("T2");

        assertFalse(dockingService.assignBay(second, bay));

        assertLinked(first, bay);
        assertEquals(TransportState.WAITING, second.getState());
        assertNull(second.getDockingBay());
    }

    @Test
    void assignBayRejectsClosedBay() {
        DockingBay bay = bay("B1");
        assertTrue(dockingService.closeBay(bay));
        Transport transport = waitingTransport("T1");

        assertFalse(dockingService.assignBay(transport, bay));

        assertEquals(DockingBayStatus.CLOSED, bay.getStatus());
        assertNull(bay.getAssignedTransport());
        assertEquals(TransportState.WAITING, transport.getState());
        assertNull(transport.getDockingBay());
    }

    /**
     * Below tests are for exchanging bays.
     */
    @Test
    void exchangeSwapsBaysOfTwoDockedTransports() {
        DockingBay bay1 = bay("B1");
        DockingBay bay2 = bay("B2");
        Transport transport1 = dockedTransport("T1", bay1);
        Transport transport2 = dockedTransport("T2", bay2);

        DockingBay[] newBays = dockingService.exchangeBay(transport1, transport2);

        assertNotNull(newBays);
        assertSame(bay2, newBays[0]);
        assertSame(bay1, newBays[1]);
        assertLinked(transport1, bay2);
        assertLinked(transport2, bay1);
    }

    @Test
    void exchangeIsAllowedForReadyTransports() {
        DockingBay bay1 = bay("B1");
        DockingBay bay2 = bay("B2");
        Transport transport1 = dockedTransport("T1", bay1);
        Transport transport2 = dockedTransport("T2", bay2);
        transport1.setState(TransportState.READY);
        transport2.setState(TransportState.READY);

        assertNotNull(dockingService.exchangeBay(transport1, transport2));

        assertLinked(transport1, bay2);
        assertLinked(transport2, bay1);
    }

    @Test
    void exchangeIsRejectedWhenOneTransportIsServicingAndChangesNothing() {
        DockingBay bay1 = bay("B1");
        DockingBay bay2 = bay("B2");
        Transport transport1 = dockedTransport("T1", bay1);
        Transport transport2 = dockedTransport("T2", bay2);
        transport2.setState(TransportState.SERVICING);

        assertNull(dockingService.exchangeBay(transport1, transport2));

        assertLinked(transport1, bay1);
        assertLinked(transport2, bay2);
    }

    @Test
    void exchangeIsRejectedWhenOneTransportHasNoBay() {
        DockingBay bay1 = bay("B1");
        Transport transport1 = dockedTransport("T1", bay1);
        Transport transport2 = waitingTransport("T2");

        assertNull(dockingService.exchangeBay(transport1, transport2));

        assertLinked(transport1, bay1);
        assertNull(transport2.getDockingBay());
    }

    @Test
    void exchangeWithItselfIsRejected() {
        DockingBay bay1 = bay("B1");
        Transport transport = dockedTransport("T1", bay1);

        assertNull(dockingService.exchangeBay(transport, transport));
        assertLinked(transport, bay1);
    }

    /**
     * Below tests are for closing and reopening bays.
     */
    @Test
    void emptyBayCanBeClosedAndReopened() {
        DockingBay bay = bay("B1");

        assertTrue(dockingService.closeBay(bay));
        assertEquals(DockingBayStatus.CLOSED, bay.getStatus());

        assertTrue(dockingService.openBay(bay));
        assertEquals(DockingBayStatus.AVAILABLE, bay.getStatus());
    }

    @Test
    void occupiedBayCannotBeClosed() {
        DockingBay bay = bay("B1");
        Transport transport = dockedTransport("T1", bay);

        assertFalse(dockingService.closeBay(bay));
        assertLinked(transport, bay);
    }

    @Test
    void closedBayCannotBeClosedAgainAndOpenBayCannotBeReopened() {
        DockingBay bay = bay("B1");
        assertFalse(dockingService.openBay(bay), "An AVAILABLE bay cannot be reopened");
        assertTrue(dockingService.closeBay(bay));
        assertFalse(dockingService.closeBay(bay), "A CLOSED bay cannot be closed again");
    }

    /**
     * Below tests are for departures.
     */
    @Test
    void departureOfReadyTransportReleasesBay() {
        DockingBay bay = bay("B1");
        Transport transport = readyToDepartTransport("T1", bay);

        assertTrue(dockingService.processDeparture(transport));

        assertEquals(TransportState.DEPARTED, transport.getState());
        assertNull(transport.getDockingBay());
        assertEmptyAndAvailable(bay);
    }

    @Test
    void readyTransportDoesNotDepartBeforeItsDepartureTime() {
        DockingBay bay = bay("B1");
        Transport transport = dockedTransport("T1", bay);
        transport.setState(TransportState.READY);

        assertFalse(dockingService.processDeparture(transport));

        assertEquals(TransportState.READY, transport.getState());
        assertLinked(transport, bay);
    }

    @Test
    void transportThatIsNotReadyDoesNotDepart() {
        DockingBay bay = bay("B1");
        Transport transport = dockedTransport("T1", bay);
        transport.setScheduledDeparture(LocalDateTime.now().minusSeconds(1));

        assertFalse(dockingService.processDeparture(transport));

        assertEquals(TransportState.DOCKED, transport.getState());
        assertLinked(transport, bay);
    }

    @Test
    void transportCannotDepartTwice() {
        DockingBay bay = bay("B1");
        Transport transport = readyToDepartTransport("T1", bay);

        assertTrue(dockingService.processDeparture(transport));
        assertFalse(dockingService.processDeparture(transport));
    }

    /**
     * Below tests are for handleRequest method.
     */
    @Test
    void allocateByRequestUsesFormParameterNames() {
        DockingBay bay = bay("B1");
        Transport transport = waitingTransport("T1");

        Response response = dockingService.handleRequest(new Request(RequestType.BAY_ALLOCATED,
                Map.of("transportID", "t1", "bayID", "b1"), new Client("c1", "client")));

        assertTrue(response.isSuccessful(), response.getMessage());
        assertLinked(transport, bay);
    }

    @Test
    void exchangeByRequestReportsTheNewBays() {
        DockingBay bay1 = bay("B1");
        DockingBay bay2 = bay("B2");
        Transport transport1 = dockedTransport("T1", bay1);
        Transport transport2 = dockedTransport("T2", bay2);

        Response response = dockingService.handleRequest(new Request(RequestType.BAY_EXCHANGED,
                Map.of("firstTransportID", "T1", "secondTransportID", "T2"), new Client("c1", "client")));

        assertTrue(response.isSuccessful(), response.getMessage());
        assertTrue(response.getMessage().contains("T1 is now at bay B2"), response.getMessage());
        assertTrue(response.getMessage().contains("T2 is now at bay B1"), response.getMessage());
        assertLinked(transport1, bay2);
        assertLinked(transport2, bay1);
    }

    @Test
    void clientCannotCloseBayByRequest() {
        DockingBay bay = bay("B1");

        Response response = dockingService.handleRequest(new Request(RequestType.BAY_CLOSED,
                Map.of("bayID", "B1"), new Client("c1", "client")));

        assertFalse(response.isSuccessful());
        assertEquals(DockingBayStatus.AVAILABLE, bay.getStatus());
    }

    @Test
    void administratorCanCloseAndReopenBayByRequest() {
        DockingBay bay = bay("B1");
        Administrator admin = new Administrator("a1", "admin");

        assertTrue(dockingService.handleRequest(new Request(RequestType.BAY_CLOSED,
                Map.of("bayID", "B1"), admin)).isSuccessful());
        assertEquals(DockingBayStatus.CLOSED, bay.getStatus());

        assertTrue(dockingService.handleRequest(new Request(RequestType.BAY_OPENED,
                Map.of("bayID", "B1"), admin)).isSuccessful());
        assertEquals(DockingBayStatus.AVAILABLE, bay.getStatus());
    }

    @Test
    void requestForUnknownBayOrTransportFails() {
        bay("B1");
        waitingTransport("T1");
        Client client = new Client("c1", "client");

        assertFalse(dockingService.handleRequest(new Request(RequestType.BAY_ALLOCATED,
                Map.of("transportID", "NOPE", "bayID", "B1"), client)).isSuccessful());
        assertFalse(dockingService.handleRequest(new Request(RequestType.BAY_ALLOCATED,
                Map.of("transportID", "T1", "bayID", "NOPE"), client)).isSuccessful());
    }

    /**
     * Below tests are for concurrency checks between clients.
     */
    @Test
    void manyTransportsRacingForOneBayOnlyOneWins() throws InterruptedException {
        DockingBay bay = bay("B1");
        List<Transport> transports = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            transports.add(waitingTransport("T" + i));
        }

        boolean[] results = runConcurrently(50,
                i -> dockingService.assignBay(transports.get(i), bay));

        assertEquals(1, countSuccesses(results), "Exactly one transport should get the bay");
        for (int i = 0; i < 50; i++) {
            Transport transport = transports.get(i);
            if (results[i]) {
                assertEquals(TransportState.DOCKED, transport.getState());
                assertLinked(transport, bay);
            } else {
                assertEquals(TransportState.WAITING, transport.getState());
                assertNull(transport.getDockingBay());
            }
        }
    }

    @Test
    void oneTransportRacingForManyBaysGetsOnlyOne() throws InterruptedException {
        Transport transport = waitingTransport("T1");
        List<DockingBay> bays = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            bays.add(bay("B" + i));
        }

        boolean[] results = runConcurrently(50,
                i -> dockingService.assignBay(transport, bays.get(i)));

        assertEquals(1, countSuccesses(results), "A transport can only be given one bay");
        int occupied = 0;
        for (DockingBay bay : bays) {
            if (bay.getStatus() == DockingBayStatus.OCCUPIED) {
                occupied++;
                assertLinked(transport, bay);
            } else {
                assertEmptyAndAvailable(bay);
            }
        }
        assertEquals(1, occupied);
    }

    @Test
    void adminClosingBayWhileClientAllocatesItNeverLeavesBothDone() throws InterruptedException {
        for (int round = 0; round < 200; round++) {
            setUp();
            DockingBay bay = bay("B1");
            Transport transport = waitingTransport("T1");

            boolean[] results = runConcurrently(2,
                    i -> i == 0 ? dockingService.closeBay(bay) : dockingService.assignBay(transport, bay));

            assertEquals(1, countSuccesses(results),
                    "Round " + round + ": exactly one of close and allocate should succeed");
            if (results[0]) {
                assertEquals(DockingBayStatus.CLOSED, bay.getStatus());
                assertNull(bay.getAssignedTransport());
                assertEquals(TransportState.WAITING, transport.getState());
                assertNull(transport.getDockingBay());
            } else {
                assertEquals(TransportState.DOCKED, transport.getState());
                assertLinked(transport, bay);
            }
        }
    }

    @Test
    void manyConcurrentSwapsKeepEveryTransportInExactlyOneBay() throws InterruptedException {
        int count = 10;
        List<Transport> transports = new ArrayList<>();
        List<DockingBay> bays = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            DockingBay bay = bay("B" + i);
            bays.add(bay);
            transports.add(dockedTransport("T" + i, bay));
        }

        boolean[] results = runConcurrently(400, i -> {
            int a = i % count;
            int b = (a + 1 + (i / count) % (count - 1)) % count;
            return dockingService.exchangeBay(transports.get(a), transports.get(b)) != null;
        });

        assertEquals(400, countSuccesses(results), "Every swap of two docked transports should succeed");
        Set<DockingBay> usedBays = new HashSet<>();
        for (Transport transport : transports) {
            DockingBay bay = transport.getDockingBay();
            assertNotNull(bay, transport.getTransportID() + " lost its bay");
            assertLinked(transport, bay);
            assertTrue(usedBays.add(bay), "Bay " + bay.getBayID() + " was given to two transports");
        }
        assertEquals(count, usedBays.size());
    }

    @Test
    void oppositeSwapsOnTheSamePairDoNotDeadlock() throws InterruptedException {
        DockingBay bay1 = bay("B1");
        DockingBay bay2 = bay("B2");
        Transport transport1 = dockedTransport("T1", bay1);
        Transport transport2 = dockedTransport("T2", bay2);

        boolean[] results = runConcurrently(400, i -> i % 2 == 0
                ? dockingService.exchangeBay(transport1, transport2) != null
                : dockingService.exchangeBay(transport2, transport1) != null);

        assertEquals(400, countSuccesses(results));
        assertLinked(transport1, bay1);
        assertLinked(transport2, bay2);
    }

    /**
     * Below tests are for the background departure racing against client operations.
     */
    @Test
    void departureDuringSwapLeavesConsistentStateAndDoesNotCrash() throws InterruptedException {
        for (int round = 0; round < 1000; round++) {
            setUp();
            DockingBay bay1 = bay("B1");
            DockingBay bay2 = bay("B2");
            Transport departing = readyToDepartTransport("T1", bay1);
            Transport staying = dockedTransport("T2", bay2);

            boolean[] results = runConcurrently(2, i -> i == 0
                    ? dockingService.processDeparture(departing)
                    : dockingService.handleRequest(new Request(RequestType.BAY_EXCHANGED,
                    Map.of("firstTransportID", "T1", "secondTransportID", "T2"),
                    new Client("c1", "client"))).isSuccessful());

            assertTrue(results[0], "Round " + round + ": the overdue READY transport should always depart");
            assertEquals(TransportState.DEPARTED, departing.getState());
            assertNull(departing.getDockingBay());

            DockingBay stayingBay = staying.getDockingBay();
            assertNotNull(stayingBay);
            assertLinked(staying, stayingBay);
            DockingBay freedBay = stayingBay == bay1 ? bay2 : bay1;
            assertEmptyAndAvailable(freedBay);
            assertSame(results[1] ? bay1 : bay2, stayingBay,
                    "Round " + round + ": staying transport should only have moved if the swap succeeded");
        }
    }

    @Test
    void departureWhileOthersRaceForTheFreedBayGivesItToAtMostOne() throws InterruptedException {
        for (int round = 0; round < 100; round++) {
            setUp();
            DockingBay bay = bay("B1");
            Transport departing = readyToDepartTransport("T0", bay);
            List<Transport> waiting = new ArrayList<>();
            for (int i = 1; i <= 10; i++) {
                waiting.add(waitingTransport("T" + i));
            }

            boolean[] results = runConcurrently(11, i -> i == 0
                    ? dockingService.processDeparture(departing)
                    : dockingService.assignBay(waiting.get(i - 1), bay));

            assertTrue(results[0]);
            assertEquals(TransportState.DEPARTED, departing.getState());
            int docked = countSuccesses(results) - 1;
            assertTrue(docked <= 1, "Round " + round + ": the freed bay was given to " + docked + " transports");
            if (docked == 1) {
                Transport winner = bay.getAssignedTransport();
                assertNotNull(winner);
                assertTrue(waiting.contains(winner));
                assertLinked(winner, bay);
            } else {
                assertEmptyAndAvailable(bay);
            }
        }
    }

    @Test
    void adminClosingBayDuringDepartureOnlyClosesItOnceEmpty() throws InterruptedException {
        for (int round = 0; round < 200; round++) {
            setUp();
            DockingBay bay = bay("B1");
            Transport departing = readyToDepartTransport("T1", bay);

            boolean[] results = runConcurrently(2,
                    i -> i == 0 ? dockingService.processDeparture(departing) : dockingService.closeBay(bay));

            assertTrue(results[0]);
            assertEquals(TransportState.DEPARTED, departing.getState());
            assertNull(bay.getAssignedTransport());
            assertEquals(results[1] ? DockingBayStatus.CLOSED : DockingBayStatus.AVAILABLE, bay.getStatus());
        }
    }

    @Test
    void concurrentDeparturesOfManyTransportsReleaseEveryBay() throws InterruptedException {
        int count = 50;
        List<Transport> transports = new ArrayList<>();
        List<DockingBay> bays = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            DockingBay bay = bay("B" + i);
            bays.add(bay);
            transports.add(readyToDepartTransport("T" + i, bay));
        }

        boolean[] results = runConcurrently(count * 2,
                i -> dockingService.processDeparture(transports.get(i % count)));

        assertEquals(count, countSuccesses(results), "Each transport should depart exactly once");
        for (Transport transport : transports) {
            assertEquals(TransportState.DEPARTED, transport.getState());
            assertNull(transport.getDockingBay());
        }
        for (DockingBay bay : bays) {
            assertEmptyAndAvailable(bay);
        }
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