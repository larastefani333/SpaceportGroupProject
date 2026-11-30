package service;

import communication.Request;
import communication.Response;
import model.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class MaintenanceServiceTest {

    private TransportService transportService;
    private MaintenanceService maintenanceService;

    @BeforeEach
    void setUp() {
        transportService = new TransportService();
        maintenanceService = new MaintenanceService(transportService);
    }

    /**
     * Helper methods to build test data.
     */
    private MaintenanceTeam team(String id) {
        assertTrue(maintenanceService.registerTeam(id));
        return maintenanceService.getTeam(id);
    }

    private Transport dockedTransport(String id) {
        Transport transport = new Transport(id, LocalDateTime.now().plusDays(1), 100);
        assertTrue(transportService.addTransport(transport));
        transport.setDockingBay(new DockingBay("B-" + id));
        transport.setState(TransportState.DOCKED);
        return transport;
    }

    private Transport servicingTransport(String id, MaintenanceTeam team) {
        Transport transport = dockedTransport(id);
        assertTrue(maintenanceService.assignTeam(transport, team));
        return transport;
    }

    /**
     * Checks the transport and team point at each other, the transport is SERVICING and the team is BUSY.
     */
    private void assertServicing(Transport transport, MaintenanceTeam team) {
        assertEquals(TransportState.SERVICING, transport.getState());
        assertSame(team, transport.getMaintenanceTeam());
        assertSame(transport, team.getAssignedTransport());
        assertEquals(MaintenanceTeamStatus.BUSY, team.getStatus());
    }

    private void assertTeamFree(MaintenanceTeam team) {
        assertEquals(MaintenanceTeamStatus.AVAILABLE, team.getStatus());
        assertNull(team.getAssignedTransport());
    }

    /**
     * Below tests are for registering and finding teams.
     */
    @Test
    void registerTeamRejectsDuplicateIdIgnoringCase() {
        team("M1");
        assertFalse(maintenanceService.registerTeam("m1"));
        assertEquals(1, maintenanceService.getTeams().size());
    }

    @Test
    void registerTeamRejectsBlankId() {
        assertFalse(maintenanceService.registerTeam(" "));
        assertFalse(maintenanceService.registerTeam(null));
    }

    /**
     * Below tests are for assigning teams.
     */
    @Test
    void assignTeamMovesDockedTransportToServicing() {
        MaintenanceTeam team = team("M1");
        Transport transport = dockedTransport("T1");

        assertTrue(maintenanceService.assignTeam(transport, team));

        assertServicing(transport, team);
    }

    @Test
    void assignTeamIsRejectedUnlessTransportIsDocked() {
        TransportState[] invalidStates = {TransportState.WAITING, TransportState.SERVICING,
                TransportState.READY, TransportState.DEPARTED};
        for (TransportState state : invalidStates) {
            MaintenanceTeam team = team("M-" + state);
            Transport transport = dockedTransport("T-" + state);
            transport.setState(state);

            assertFalse(maintenanceService.assignTeam(transport, team), "Assign should be rejected when " + state);

            assertEquals(state, transport.getState());
            assertNull(transport.getMaintenanceTeam());
            assertTeamFree(team);
        }
    }

    @Test
    void busyTeamCannotBeAssignedToAnotherTransport() {
        MaintenanceTeam team = team("M1");
        Transport first = servicingTransport("T1", team);
        Transport second = dockedTransport("T2");

        assertFalse(maintenanceService.assignTeam(second, team));

        assertServicing(first, team);
        assertEquals(TransportState.DOCKED, second.getState());
        assertNull(second.getMaintenanceTeam());
    }

    @Test
    void decommissionedTeamCannotBeAssigned() {
        MaintenanceTeam team = team("M1");
        assertTrue(maintenanceService.decommissionTeam(team));
        Transport transport = dockedTransport("T1");

        assertFalse(maintenanceService.assignTeam(transport, team));

        assertEquals(TransportState.DOCKED, transport.getState());
        assertNull(transport.getMaintenanceTeam());
        assertEquals(MaintenanceTeamStatus.INACTIVE, team.getStatus());
    }

    /**
     * Below tests are for completing maintenance.
     */
    @Test
    void completeMaintenanceMovesTransportToReadyAndFreesTeam() {
        MaintenanceTeam team = team("M1");
        Transport transport = servicingTransport("T1", team);

        assertTrue(maintenanceService.completeMaintenance(transport));

        assertEquals(TransportState.READY, transport.getState());
        assertNull(transport.getMaintenanceTeam());
        assertTeamFree(team);
    }

    @Test
    void completeMaintenanceIsRejectedWhenTransportIsNotBeingServiced() {
        Transport transport = dockedTransport("T1");

        assertFalse(maintenanceService.completeMaintenance(transport));
        assertEquals(TransportState.DOCKED, transport.getState());
    }

    @Test
    void maintenanceCannotBeCompletedTwice() {
        MaintenanceTeam team = team("M1");
        Transport transport = servicingTransport("T1", team);

        assertTrue(maintenanceService.completeMaintenance(transport));
        assertFalse(maintenanceService.completeMaintenance(transport));
        assertEquals(TransportState.READY, transport.getState());
    }

    @Test
    void freedTeamCanServiceAnotherTransport() {
        MaintenanceTeam team = team("M1");
        Transport first = servicingTransport("T1", team);
        assertTrue(maintenanceService.completeMaintenance(first));
        Transport second = dockedTransport("T2");

        assertTrue(maintenanceService.assignTeam(second, team));

        assertServicing(second, team);
    }

    /**
     * Below tests are for decommissioning teams.
     */
    @Test
    void availableTeamCanBeDecommissioned() {
        MaintenanceTeam team = team("M1");
        assertTrue(maintenanceService.decommissionTeam(team));
        assertEquals(MaintenanceTeamStatus.INACTIVE, team.getStatus());
    }

    @Test
    void busyTeamCannotBeDecommissioned() {
        MaintenanceTeam team = team("M1");
        Transport transport = servicingTransport("T1", team);

        assertFalse(maintenanceService.decommissionTeam(team));
        assertServicing(transport, team);
    }

    /**
     * Below tests are for handleRequest method.
     */
    @Test
    void assignAndCompleteByRequestUseFormParameterNames() {
        MaintenanceTeam team = team("M1");
        Transport transport = dockedTransport("T1");
        Client client = new Client("c1", "client");

        Response assigned = maintenanceService.handleRequest(new Request(RequestType.MAINTENANCE_ASSIGNED,
                Map.of("transportID", "t1", "teamID", "m1"), client));
        assertTrue(assigned.isSuccessful(), assigned.getMessage());
        assertServicing(transport, team);

        Response completed = maintenanceService.handleRequest(new Request(RequestType.MAINTENANCE_COMPLETED,
                Map.of("transportID", "T1"), client));
        assertTrue(completed.isSuccessful(), completed.getMessage());
        assertEquals(TransportState.READY, transport.getState());
        assertTeamFree(team);
    }

    @Test
    void clientCannotDecommissionTeamByRequest() {
        MaintenanceTeam team = team("M1");

        Response response = maintenanceService.handleRequest(new Request(RequestType.MAINTENANCE_DECOMMISSIONED,
                Map.of("teamID", "M1"), new Client("c1", "client")));

        assertFalse(response.isSuccessful());
        assertTeamFree(team);
    }

    @Test
    void administratorCanDecommissionTeamByRequest() {
        MaintenanceTeam team = team("M1");

        Response response = maintenanceService.handleRequest(new Request(RequestType.MAINTENANCE_DECOMMISSIONED,
                Map.of("teamID", "M1"), new Administrator("a1", "admin")));

        assertTrue(response.isSuccessful(), response.getMessage());
        assertEquals(MaintenanceTeamStatus.INACTIVE, team.getStatus());
    }

    @Test
    void requestForUnknownTeamOrTransportFails() {
        team("M1");
        dockedTransport("T1");
        Client client = new Client("c1", "client");

        assertFalse(maintenanceService.handleRequest(new Request(RequestType.MAINTENANCE_ASSIGNED,
                Map.of("transportID", "NOPE", "teamID", "M1"), client)).isSuccessful());
        assertFalse(maintenanceService.handleRequest(new Request(RequestType.MAINTENANCE_ASSIGNED,
                Map.of("transportID", "T1", "teamID", "NOPE"), client)).isSuccessful());
    }

    /**
     * Below tests are for concurrency checks.
     */
    @Test
    void manyTeamsRacingForOneTransportOnlyOneIsAssigned() throws InterruptedException {
        Transport transport = dockedTransport("T1");
        List<MaintenanceTeam> teams = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            teams.add(team("M" + i));
        }

        boolean[] results = runConcurrently(50,
                i -> maintenanceService.assignTeam(transport, teams.get(i)));

        assertEquals(1, countSuccesses(results), "A transport can only have one team");
        for (int i = 0; i < 50; i++) {
            if (results[i]) {
                assertServicing(transport, teams.get(i));
            } else {
                assertTeamFree(teams.get(i));
            }
        }
    }

    @Test
    void manyTransportsRacingForOneTeamOnlyOneIsServiced() throws InterruptedException {
        MaintenanceTeam team = team("M1");
        List<Transport> transports = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            transports.add(dockedTransport("T" + i));
        }

        boolean[] results = runConcurrently(50,
                i -> maintenanceService.assignTeam(transports.get(i), team));

        assertEquals(1, countSuccesses(results), "A team can only work on one transport");
        for (int i = 0; i < 50; i++) {
            Transport transport = transports.get(i);
            if (results[i]) {
                assertServicing(transport, team);
            } else {
                assertEquals(TransportState.DOCKED, transport.getState());
                assertNull(transport.getMaintenanceTeam());
            }
        }
    }

    @Test
    void concurrentCompletionsOfTheSameMaintenanceOnlySucceedOnce() throws InterruptedException {
        MaintenanceTeam team = team("M1");
        Transport transport = servicingTransport("T1", team);

        boolean[] results = runConcurrently(50,
                i -> maintenanceService.completeMaintenance(transport));

        assertEquals(1, countSuccesses(results));
        assertEquals(TransportState.READY, transport.getState());
        assertNull(transport.getMaintenanceTeam());
        assertTeamFree(team);
    }

    @Test
    void completingMaintenanceWhileTeamIsReassignedStaysConsistent() throws InterruptedException {
        for (int round = 0; round < 200; round++) {
            setUp();
            MaintenanceTeam team = team("M1");
            Transport finishing = servicingTransport("T1", team);
            Transport next = dockedTransport("T2");

            boolean[] results = runConcurrently(2, i -> i == 0
                    ? maintenanceService.completeMaintenance(finishing)
                    : maintenanceService.assignTeam(next, team));

            assertTrue(results[0], "Round " + round + ": completion should always succeed");
            assertEquals(TransportState.READY, finishing.getState());
            assertNull(finishing.getMaintenanceTeam());
            if (results[1]) {
                assertServicing(next, team);
            } else {
                assertTeamFree(team);
                assertEquals(TransportState.DOCKED, next.getState());
                assertNull(next.getMaintenanceTeam());
            }
        }
    }

    @Test
    void adminDecommissioningTeamWhileClientAssignsItNeverLeavesBothDone() throws InterruptedException {
        for (int round = 0; round < 200; round++) {
            setUp();
            MaintenanceTeam team = team("M1");
            Transport transport = dockedTransport("T1");

            boolean[] results = runConcurrently(2, i -> i == 0
                    ? maintenanceService.decommissionTeam(team)
                    : maintenanceService.assignTeam(transport, team));

            assertEquals(1, countSuccesses(results),
                    "Round " + round + ": exactly one of decommission and assign should succeed");
            if (results[0]) {
                assertEquals(MaintenanceTeamStatus.INACTIVE, team.getStatus());
                assertNull(team.getAssignedTransport());
                assertEquals(TransportState.DOCKED, transport.getState());
                assertNull(transport.getMaintenanceTeam());
            } else {
                assertServicing(transport, team);
            }
        }
    }

    @Test
    void manyTransportsSharingFewTeamsAllGetServicedWithoutDoubleBooking() throws InterruptedException {
        int teamCount = 5;
        int transportCount = 40;
        List<MaintenanceTeam> teams = new ArrayList<>();
        for (int i = 0; i < teamCount; i++) {
            teams.add(team("M" + i));
        }
        List<Transport> transports = new ArrayList<>();
        for (int i = 0; i < transportCount; i++) {
            transports.add(dockedTransport("T" + i));
        }

        boolean[] results = runConcurrently(transportCount, i -> {
            Transport transport = transports.get(i);
            long deadline = System.currentTimeMillis() + 5_000;
            int attempt = i;
            while (System.currentTimeMillis() < deadline) {
                MaintenanceTeam team = teams.get(attempt++ % teamCount);
                if (maintenanceService.assignTeam(transport, team)) {
                    boolean exclusive = team.getAssignedTransport() == transport
                            && transport.getMaintenanceTeam() == team;
                    return maintenanceService.completeMaintenance(transport) && exclusive;
                }
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    return false;
                }
            }
            return false;
        });

        assertEquals(transportCount, countSuccesses(results),
                "Every transport should be serviced once, by a team no other transport had at the same time");
        for (Transport transport : transports) {
            assertEquals(TransportState.READY, transport.getState());
            assertNull(transport.getMaintenanceTeam());
        }
        for (MaintenanceTeam team : teams) {
            assertTeamFree(team);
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