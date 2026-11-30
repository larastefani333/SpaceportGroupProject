package infrastructure;

import model.DockingBay;
import model.DockingBayStatus;
import model.Transport;
import model.TransportState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import service.CargoService;
import service.DockingService;
import service.TransportService;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

class DepartureSchedulerTest {

    private static final long INTERVAL_MILLIS = 5;

    private TransportService transportService;
    private DockingService dockingService;
    private CargoService cargoService;
    private DepartureScheduler scheduler;

    @BeforeEach
    void setUp() {
        transportService = new TransportService();
        dockingService = new DockingService(transportService);
        cargoService = new CargoService(transportService);
        scheduler = new DepartureScheduler(transportService, dockingService, null, INTERVAL_MILLIS);
    }

    @AfterEach
    void tearDown() {
        scheduler.stop();
    }

    /**
     * Below tests are for the scheduler on its own.
     */
    @Test
    void schedulerDepartsReadyTransportOnceItsTimeHasPassed() {
        DockingBay bay = bay("B1");
        Transport transport = readyTransport("T1", bay, LocalDateTime.now().minusSeconds(1));

        scheduler.start();

        assertTrue(waitUntil(() -> transport.getState() == TransportState.DEPARTED, 2000),
                "The scheduler should depart an overdue READY transport by itself");
        assertNull(transport.getDockingBay());
        assertEmptyAndAvailable(bay);
    }

    @Test
    void schedulerWaitsUntilTheDepartureTime() {
        DockingBay bay = bay("B1");
        Transport transport = readyTransport("T1", bay, LocalDateTime.now().plusSeconds(1));

        scheduler.start();

        assertFalse(waitUntil(() -> transport.getState() == TransportState.DEPARTED, 300),
                "The transport must not depart before its scheduled time");
        assertTrue(waitUntil(() -> transport.getState() == TransportState.DEPARTED, 3000),
                "The transport should depart once its scheduled time is reached");
        assertEmptyAndAvailable(bay);
    }

    @Test
    void schedulerLeavesTransportsThatAreNotReady() {
        DockingBay bay1 = bay("B1");
        DockingBay bay2 = bay("B2");
        Transport docked = dockedTransport("T1", bay1);
        Transport servicing = dockedTransport("T2", bay2);
        servicing.setState(TransportState.SERVICING);
        docked.setScheduledDeparture(LocalDateTime.now().minusSeconds(1));
        servicing.setScheduledDeparture(LocalDateTime.now().minusSeconds(1));

        scheduler.start();

        assertFalse(waitUntil(() -> docked.getState() == TransportState.DEPARTED
                        || servicing.getState() == TransportState.DEPARTED, 300),
                "Only READY transports may depart, even when their time has passed");
        assertSame(bay1, docked.getDockingBay());
        assertSame(bay2, servicing.getDockingBay());
    }

    /**
     * Below tests run client operations while the scheduler departs the same transports.
     */
    @Test
    void cargoOperationsDuringDeparturesNeverLoseOrAddCargo() throws InterruptedException {
        int transportCount = 20;
        int threadsPerTransport = 2;
        List<Transport> transports = new ArrayList<>();
        for (int i = 0; i < transportCount; i++) {
            Transport transport = readyTransport("T" + i, bay("B" + i), LocalDateTime.now().plusNanos(i * 15_000_000L));
            transport.setCurrentCargo(50);
            transports.add(transport);
        }

        int threadCount = transportCount * threadsPerTransport;
        int[] loads = new int[threadCount];
        int[] unloads = new int[threadCount];
        scheduler.start();

        runConcurrently(threadCount, i -> {
            Transport transport = transports.get(i % transportCount);
            long deadline = System.currentTimeMillis() + 5000;
            while (transport.getState() != TransportState.DEPARTED && System.currentTimeMillis() < deadline) {
                if (cargoService.loadCargo(transport, 1)) {
                    loads[i]++;
                }
                if (cargoService.unloadCargo(transport, 1)) {
                    unloads[i]++;
                }
            }
            return true;
        });

        for (int t = 0; t < transportCount; t++) {
            Transport transport = transports.get(t);
            assertEquals(TransportState.DEPARTED, transport.getState(), transport.getTransportID() + " should have departed");
            assertNull(transport.getDockingBay());

            int expected = 50;
            for (int i = t; i < threadCount; i += transportCount) {
                expected += loads[i] - unloads[i];
            }
            assertEquals(expected, transport.getCurrentCargo(), transport.getTransportID() + " lost or gained cargo");

            assertFalse(cargoService.loadCargo(transport, 1));
        }
        for (DockingBay bay : dockingService.getBays()) {
            assertEmptyAndAvailable(bay);
        }
    }

    @Test
    void bayExchangesDuringDeparturesKeepEveryBayConsistent() throws InterruptedException {
        int pairs = 10;
        List<Transport> departing = new ArrayList<>();
        List<Transport> staying = new ArrayList<>();
        for (int i = 0; i < pairs; i++) {
            departing.add(readyTransport("D" + i, bay("BD" + i), LocalDateTime.now().plusNanos(i * 20_000_000L)));
            staying.add(dockedTransport("S" + i, bay("BS" + i)));
        }
        scheduler.start();

        runConcurrently(pairs, i -> {
            Transport leaving = departing.get(i);
            long deadline = System.currentTimeMillis() + 5000;
            int next = i;
            while (leaving.getState() != TransportState.DEPARTED && System.currentTimeMillis() < deadline) {
                dockingService.exchangeBay(leaving, staying.get(next));
                next = (next + 1) % pairs;
            }
            return true;
        });

        Set<DockingBay> occupied = new HashSet<>();
        for (Transport transport : departing) {
            assertEquals(TransportState.DEPARTED, transport.getState(), transport.getTransportID() + " should have departed");
            assertNull(transport.getDockingBay());
        }
        for (Transport transport : staying) {
            DockingBay bay = transport.getDockingBay();
            assertNotNull(bay, transport.getTransportID() + " lost its bay");
            assertLinked(transport, bay);
            assertTrue(occupied.add(bay), "Bay " + bay.getBayID() + " was given to two transports");
        }
        for (DockingBay bay : dockingService.getBays()) {
            if (!occupied.contains(bay)) {
                assertEmptyAndAvailable(bay);
            }
        }
    }

    @Test
    void waitingTransportsRacingForBaysFreedByDeparturesGetOneEach() throws InterruptedException {
        int bayCount = 5;
        int waitingCount = 15;
        List<DockingBay> bays = new ArrayList<>();
        for (int i = 0; i < bayCount; i++) {
            DockingBay bay = bay("B" + i);
            bays.add(bay);
            readyTransport("R" + i, bay, LocalDateTime.now().plusNanos(i * 20_000_000L));
        }
        List<Transport> waiting = new ArrayList<>();
        for (int i = 0; i < waitingCount; i++) {
            waiting.add(waitingTransport("W" + i));
        }
        scheduler.start();

        boolean[] docked = runConcurrently(waitingCount, i -> {
            Transport transport = waiting.get(i);
            long deadline = System.currentTimeMillis() + 3000;
            while (!allTakenByWaiting(bays, waiting) && System.currentTimeMillis() < deadline) {
                for (DockingBay bay : bays) {
                    if (dockingService.assignBay(transport, bay)) {
                        return true;
                    }
                }
            }
            return false;
        });

        int dockedCount = 0;
        for (boolean result : docked) {
            if (result) {
                dockedCount++;
            }
        }
        assertEquals(bayCount, dockedCount, "Every freed bay should be taken by exactly one waiting transport");
        for (DockingBay bay : bays) {
            Transport holder = bay.getAssignedTransport();
            assertNotNull(holder, "Bay " + bay.getBayID() + " should have been reallocated");
            assertTrue(waiting.contains(holder));
            assertLinked(holder, bay);
        }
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
     * A READY transport in the given bay, departing at the given time.
     */
    private Transport readyTransport(String id, DockingBay bay, LocalDateTime departure) {
        Transport transport = dockedTransport(id, bay);
        transport.setState(TransportState.READY);
        transport.setScheduledDeparture(departure);
        return transport;
    }

    private void assertLinked(Transport transport, DockingBay bay) {
        assertSame(bay, transport.getDockingBay(), transport.getTransportID() + " should be in bay " + bay.getBayID());
        assertSame(transport, bay.getAssignedTransport(), "Bay " + bay.getBayID() + " should hold " + transport.getTransportID());
        assertEquals(DockingBayStatus.OCCUPIED, bay.getStatus());
    }

    private void assertEmptyAndAvailable(DockingBay bay) {
        assertNull(bay.getAssignedTransport(), "Bay " + bay.getBayID() + " should be empty");
        assertEquals(DockingBayStatus.AVAILABLE, bay.getStatus());
    }

    private boolean allTakenByWaiting(List<DockingBay> bays, List<Transport> waiting) {
        for (DockingBay bay : bays) {
            if (!waiting.contains(bay.getAssignedTransport())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Polls the condition every few milliseconds until it is true or the time runs out.
     */
    private boolean waitUntil(BooleanSupplier condition, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            try {
                Thread.sleep(5);
            } catch (InterruptedException e) {
                return false;
            }
        }
        return condition.getAsBoolean();
    }

    /**
     * Helper methods for the concurrency tests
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
}