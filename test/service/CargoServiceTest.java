package service;

import communication.Request;
import communication.Response;
import model.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;


class CargoServiceTest {

    private TransportService transportService;
    private CargoService cargoService;

    @BeforeEach
    void setUp() {
        transportService = new TransportService();
        cargoService = new CargoService(transportService);
    }

    private Transport dockedTransport(String id, int capacity, int cargo) {
        Transport transport = new Transport(id, LocalDateTime.now().plusDays(1), capacity);
        assertTrue(transportService.addTransport(transport));
        transport.setDockingBay(new DockingBay("B-" + id));
        transport.setState(TransportState.DOCKED);
        transport.setCurrentCargo(cargo);
        return transport;
    }

    /**
     * Below tests are for loading cargo.
     */
    @Test
    void loadIncreasesCargo() {
        Transport transport = dockedTransport("T1", 100, 0);
        assertTrue(cargoService.loadCargo(transport, 30));
        assertEquals(30, transport.getCurrentCargo());
    }

    @Test
    void loadUpToExactCapacityIsAllowed() {
        Transport transport = dockedTransport("T1", 100, 60);
        assertTrue(cargoService.loadCargo(transport, 40));
        assertEquals(100, transport.getCurrentCargo());
    }

    @Test
    void loadOverCapacityIsRejectedAndChangesNothing() {
        Transport transport = dockedTransport("T1", 100, 90);
        assertFalse(cargoService.loadCargo(transport, 11));
        assertEquals(90, transport.getCurrentCargo());
    }

    @Test
    void loadOfZeroOrNegativeUnitsIsRejected() {
        Transport transport = dockedTransport("T1", 100, 50);
        assertFalse(cargoService.loadCargo(transport, 0));
        assertFalse(cargoService.loadCargo(transport, -10));
        assertEquals(50, transport.getCurrentCargo());
    }

    @Test
    void loadIsRejectedWhenTransportHasNoDockingBay() {
        Transport transport = new Transport("T1", LocalDateTime.now().plusDays(1), 100);   // WAITING, no bay
        transportService.addTransport(transport);
        assertFalse(cargoService.loadCargo(transport, 10));
        assertEquals(0, transport.getCurrentCargo());
    }


    /**
     * Below tests are for the states in which cargo operations are allowed.
     */

    @Test
    void cargoOperationsAllowedWhenDockedServicingOrReady() {
        TransportState[] validStates = {TransportState.DOCKED, TransportState.SERVICING, TransportState.READY};
        for (TransportState state : validStates) {
            Transport transport = dockedTransport("T-" + state, 100, 50);
            transport.setState(state);
            assertTrue(cargoService.loadCargo(transport, 10), "Load should be allowed when " + state);
            assertTrue(cargoService.unloadCargo(transport, 5), "Unload should be allowed when " + state);
            assertEquals(55, transport.getCurrentCargo());
        }
    }

    @Test
    void cargoOperationsRejectedWhenWaitingOrDeparted() {
        TransportState[] invalidStates = {TransportState.WAITING, TransportState.DEPARTED};
        for (TransportState state : invalidStates) {
            Transport transport = dockedTransport("T-" + state, 100, 50);
            transport.setState(state);
            assertFalse(cargoService.loadCargo(transport, 10), "Load should be rejected when " + state);
            assertFalse(cargoService.unloadCargo(transport, 10), "Unload should be rejected when " + state);
            assertEquals(50, transport.getCurrentCargo());
        }
    }

    /**
     * Below tests are for unloading cargo.
     */
    @Test
    void unloadDecreasesCargo() {
        Transport transport = dockedTransport("T1", 100, 50);
        assertTrue(cargoService.unloadCargo(transport, 20));
        assertEquals(30, transport.getCurrentCargo());
    }

    @Test
    void unloadToExactlyZeroIsAllowed() {
        Transport transport = dockedTransport("T1", 100, 50);
        assertTrue(cargoService.unloadCargo(transport, 50));
        assertEquals(0, transport.getCurrentCargo());
    }

    @Test
    void unloadBelowZeroIsRejectedAndChangesNothing() {
        Transport transport = dockedTransport("T1", 100, 50);
        assertFalse(cargoService.unloadCargo(transport, 51));
        assertEquals(50, transport.getCurrentCargo());
    }

    /**
     * Below tests are for transferring cargo.
     */

    @Test
    void transferMovesCargo() {
        Transport source = dockedTransport("T1", 100, 50);
        Transport destination = dockedTransport("T2", 100, 10);
        assertTrue(cargoService.transferCargo(source, destination, 30));
        assertEquals(20, source.getCurrentCargo());
        assertEquals(40, destination.getCurrentCargo());
    }

    @Test
    void transferWithNotEnoughCargoChangesNothing() {
        Transport source = dockedTransport("T1", 100, 20);
        Transport destination = dockedTransport("T2", 100, 0);
        assertFalse(cargoService.transferCargo(source, destination, 30));
        assertEquals(20, source.getCurrentCargo());
        assertEquals(0, destination.getCurrentCargo());
    }

    @Test
    void transferToFullDestinationChangesNothing() {
        Transport source = dockedTransport("T1", 100, 50);
        Transport destination = dockedTransport("T2", 100, 90);
        assertFalse(cargoService.transferCargo(source, destination, 20));
        assertEquals(50, source.getCurrentCargo());
        assertEquals(90, destination.getCurrentCargo());
    }

    @Test
    void transferToSameTransportIsRejected() {
        Transport transport = dockedTransport("T1", 100, 50);
        assertFalse(cargoService.transferCargo(transport, transport, 10));
        assertEquals(50, transport.getCurrentCargo());
    }

    @Test
    void transferToUndockedTransportChangesNothing() {
        Transport source = dockedTransport("T1", 100, 50);
        Transport destination = new Transport("T2", LocalDateTime.now().plusDays(1), 100);   // WAITING
        transportService.addTransport(destination);
        assertFalse(cargoService.transferCargo(source, destination, 10));
        assertEquals(50, source.getCurrentCargo());
        assertEquals(0, destination.getCurrentCargo());
    }

    /**
     * Below tests are for handleRequest method.
     */

    @Test
    void loadByRequestUsesFormParameterNames() {
        Transport transport = dockedTransport("T1", 100, 0);
        Response response = cargoService.handleRequest(new Request(RequestType.CARGO_LOADED,
                Map.of("transportID", "t1", "cargoUnits", 25), new Client("c1", "client")));
        assertTrue(response.isSuccessful(), response.getMessage());
        assertEquals(25, transport.getCurrentCargo());
    }

    @Test
    void unloadByRequestReducesCargo() {
        Transport transport = dockedTransport("T1", 100, 40);
        Response response = cargoService.handleRequest(new Request(RequestType.CARGO_UNLOADED,
                Map.of("transportID", "T1", "cargoUnits", 15), new Client("c1", "client")));
        assertTrue(response.isSuccessful(), response.getMessage());
        assertEquals(25, transport.getCurrentCargo());
    }

    @Test
    void transferByRequestMovesCargo() {
        Transport source = dockedTransport("T1", 100, 50);
        Transport destination = dockedTransport("T2", 100, 0);
        Response response = cargoService.handleRequest(new Request(RequestType.CARGO_TRANSFERRED,
                Map.of("sourceTransportID", "T1", "destinationTransportID", "T2", "cargoUnits", 15),
                new Client("c1", "client")));
        assertTrue(response.isSuccessful(), response.getMessage());
        assertEquals(35, source.getCurrentCargo());
        assertEquals(15, destination.getCurrentCargo());
    }

    @Test
    void requestForUnknownTransportFails() {
        Response response = cargoService.handleRequest(new Request(RequestType.CARGO_LOADED,
                Map.of("transportID", "NOPE", "cargoUnits", 10), new Client("c1", "client")));
        assertFalse(response.isSuccessful());
    }

    @Test
    void requestWithNonNumericUnitsFails() {
        Transport transport = dockedTransport("T1", 100, 0);
        Response response = cargoService.handleRequest(new Request(RequestType.CARGO_LOADED,
                Map.of("transportID", "T1", "cargoUnits", "lots"), new Client("c1", "client")));
        assertFalse(response.isSuccessful());
        assertEquals(0, transport.getCurrentCargo());
    }

    /**
     * Below tests are for concurrency checks.
     */
    @Test
    void concurrentLoadsNeverExceedCapacity() throws InterruptedException {
        Transport transport = dockedTransport("T1", 100, 0);

        boolean[] results = runConcurrently(200, i -> cargoService.loadCargo(transport, 1));

        assertEquals(100, countSuccesses(results), "Exactly 100 single-unit loads fit");
        assertEquals(100, transport.getCurrentCargo());
    }

    @Test
    void concurrentUnloadsNeverGoBelowZero() throws InterruptedException {
        Transport transport = dockedTransport("T1", 100, 100);

        boolean[] results = runConcurrently(200, i -> cargoService.unloadCargo(transport, 1));

        assertEquals(100, countSuccesses(results), "Exactly 100 single-unit unloads are possible");
        assertEquals(0, transport.getCurrentCargo());
    }

    @Test
    void concurrentLoadsAndUnloadsKeepCargoConsistent() throws InterruptedException {
        Transport transport = dockedTransport("T1", 100, 50);

        boolean[] results = runConcurrently(400, i ->
                i % 2 == 0 ? cargoService.loadCargo(transport, 1) : cargoService.unloadCargo(transport, 1));

        int loaded = 0;
        int unloaded = 0;
        for (int i = 0; i < results.length; i++) {
            if (results[i]) {
                if (i % 2 == 0) {
                    loaded++;
                } else {
                    unloaded++;
                }
            }
        }

        assertEquals(50 + loaded - unloaded, transport.getCurrentCargo());
        assertTrue(transport.getCurrentCargo() >= 0 && transport.getCurrentCargo() <= 100);
    }

    @Test
    void concurrentOppositeTransfersConserveCargoAndDoNotDeadlock() throws InterruptedException {
        Transport transport1 = dockedTransport("T1", 100, 50);
        Transport transport2 = dockedTransport("T2", 100, 50);

        runConcurrently(400, i -> {
            int amount = 1 + (i % 10);
            if (i % 2 == 0) {
                return cargoService.transferCargo(transport1, transport2, amount);
            }
            return cargoService.transferCargo(transport2, transport1, amount);
        });

        assertEquals(100, transport1.getCurrentCargo() + transport2.getCurrentCargo());
        assertTrue(transport1.getCurrentCargo() >= 0 && transport1.getCurrentCargo() <= 100);
        assertTrue(transport2.getCurrentCargo() >= 0 && transport2.getCurrentCargo() <= 100);
    }

    @Test
    void concurrentTransfersAndLoadsOnSameTransportStayConsistent() throws InterruptedException {
        Transport source = dockedTransport("T1", 100, 100);
        Transport destination = dockedTransport("T2", 100, 0);

        boolean[] results = runConcurrently(300, i ->
                i % 2 == 0 ? cargoService.transferCargo(source, destination, 1)
                        : cargoService.loadCargo(destination, 1));

        int loaded = 0;
        for (int i = 1; i < results.length; i += 2) {
            if (results[i]) {
                loaded++;
            }
        }

        assertTrue(destination.getCurrentCargo() <= 100, "Destination must never exceed capacity");
        assertEquals(100 + loaded, source.getCurrentCargo() + destination.getCurrentCargo(),
                "Total cargo must equal the starting cargo plus what was loaded");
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