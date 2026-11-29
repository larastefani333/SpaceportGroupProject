package service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;

import static org.junit.jupiter.api.Assertions.*;

import model.MaintenanceTeam;
import model.MaintenanceTeamStatus;
import model.Transport;
import model.TransportState;

import java.time.LocalDateTime;
import java.util.concurrent.CountDownLatch;

public class MaintenanceConcurrencyTest {

    private MaintenanceService maintenanceService;
    private MaintenanceTeam team;
    private Transport transport;

    @BeforeEach
    void setup() {
        //initialise maintenance service
        maintenanceService = new MaintenanceService(null);

        //register team
        maintenanceService.registerTeam("MT01");
        team = maintenanceService.getTeam("MT01");

        // create docked transport
        transport = new Transport("T01", LocalDateTime.now().plusHours(1), 100);

        transport.setState(TransportState.DOCKED);
    }

    @RepeatedTest(80)
        void testConcurrentAssignmentSameTeam() throws InterruptedException {

        //create another docked transport
        Transport secondTransport = new Transport("T02", LocalDateTime.now().plusHours(1), 100);

        secondTransport.setState(TransportState.DOCKED);

        //store both thread results
        Boolean[] results = new Boolean[2];

        CountDownLatch startLatch = new CountDownLatch(1);

        //both threads try assign same team
        Thread thread1 = new Thread(() -> {
            awaitStart(startLatch);
            results[0] = maintenanceService.assignTeam(transport, team);
        });

        Thread thread2 = new Thread(() -> {
            awaitStart(startLatch);
            results[1] = maintenanceService.assignTeam(secondTransport, team);
        });

        runThreads(thread1, thread2, startLatch);

        // verify exactly one assignment succeeded
        assertNotNull(results[0]);
        assertNotNull(results[1]);
        assertNotEquals(results[0], results[1]);

        assertEquals(MaintenanceTeamStatus.BUSY, team.getStatus());

        // verify the successful and unsuccessful assignments
        Transport successfulTransport =
                results[0] ? transport : secondTransport;

        Transport unsuccessfulTransport =
                results[0] ? secondTransport : transport;

        assertEquals(TransportState.SERVICING,
                successfulTransport.getState());

        assertSame(team, successfulTransport.getMaintenanceTeam());
        assertSame(successfulTransport, team.getAssignedTransport());

        assertEquals(TransportState.DOCKED,
                unsuccessfulTransport.getState());

        assertNull(unsuccessfulTransport.getMaintenanceTeam());

    }

    @RepeatedTest(80)
    void testConcurrentAssignmentSameTransport() throws InterruptedException {

        // register another maintenance team
        maintenanceService.registerTeam("MT02");
        MaintenanceTeam secondTeam = maintenanceService.getTeam("MT02");

        Boolean[] results = new Boolean[2];

        CountDownLatch startLatch = new CountDownLatch(1);

        // both threads attempt to assign a team to the same transport
        Thread thread1 = new Thread(() -> {
            awaitStart(startLatch);
            results[0] = maintenanceService.assignTeam(transport, team);
        });

        Thread thread2 = new Thread(() -> {
            awaitStart(startLatch);
            results[1] = maintenanceService.assignTeam(transport, secondTeam);
        });

        runThreads(thread1, thread2, startLatch);

        // verify exactly one assignment succeeded
        assertNotNull(results[0]);
        assertNotNull(results[1]);
        assertNotEquals(results[0], results[1]);

        assertEquals(TransportState.SERVICING, transport.getState());

        // verify the successful and unsuccessful teams
        MaintenanceTeam successfulTeam =
                results[0] ? team : secondTeam;

        MaintenanceTeam unsuccessfulTeam =
                results[0] ? secondTeam : team;

        assertEquals(MaintenanceTeamStatus.BUSY,
                successfulTeam.getStatus());

        assertSame(successfulTeam, transport.getMaintenanceTeam());
        assertSame(transport, successfulTeam.getAssignedTransport());

        assertEquals(MaintenanceTeamStatus.AVAILABLE,
                unsuccessfulTeam.getStatus());

        assertNull(unsuccessfulTeam.getAssignedTransport());
    }

    @RepeatedTest(80)
    void testConcurrentMaintenanceCompletion() throws InterruptedException {

        // assign team before attempting completion
        assertTrue(maintenanceService.assignTeam(transport, team));

        Boolean[] results = new Boolean[2];

        CountDownLatch startLatch = new CountDownLatch(1);

        // both threads attempt to complete the same maintenance
        Thread thread1 = new Thread(() -> {
            awaitStart(startLatch);
            results[0] = maintenanceService.completeMaintenance(transport);
        });

        Thread thread2 = new Thread(() -> {
            awaitStart(startLatch);
            results[1] = maintenanceService.completeMaintenance(transport);
        });

        runThreads(thread1, thread2, startLatch);

        // verify exactly one completion succeeded
        assertNotNull(results[0]);
        assertNotNull(results[1]);
        assertNotEquals(results[0], results[1]);

        // verify final statuses
        assertEquals(TransportState.READY, transport.getState());
        assertEquals(MaintenanceTeamStatus.AVAILABLE, team.getStatus());

        // verify both assignments are cleared
        assertNull(transport.getMaintenanceTeam());
        assertNull(team.getAssignedTransport());
    }

    private void awaitStart(CountDownLatch startLatch) {
        // wait until threads are released
        try {
            startLatch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException(e);
        }
    }

    private void runThreads(Thread thread1, Thread thread2,
                            CountDownLatch startLatch)
            throws InterruptedException {

        // prevent blocked threads from hanging the test runner
        thread1.setDaemon(true);
        thread2.setDaemon(true);

        // start both threads
        thread1.start();
        thread2.start();

        // release both threads
        startLatch.countDown();

        // wait for both threads to finish
        thread1.join(2000);
        thread2.join(2000);

        // verify neither thread is stuck
        assertFalse(thread1.isAlive(), "Thread 1 did not finish");
        assertFalse(thread2.isAlive(), "Thread 2 did not finish");
    }

}
