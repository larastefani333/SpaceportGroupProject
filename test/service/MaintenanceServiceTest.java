package service;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

import model.MaintenanceTeam;
import model.MaintenanceTeamStatus;
import model.Transport;
import model.TransportState;
import java.time.LocalDateTime;

public class MaintenanceServiceTest {

    private MaintenanceService maintenanceService;
    private MaintenanceTeam team;
    private Transport transport;

    @BeforeEach //start each test with new object before each test
    void setUp() {
        //initialise maintenance service
        maintenanceService = new MaintenanceService(null);

        //register maintenance team
        maintenanceService.registerTeam("MT01");
        team = maintenanceService.getTeam("MT01");

        //create docked transport
        transport = new Transport("T01", LocalDateTime.now().plusHours(1), 100);

        transport.setState(TransportState.DOCKED);
    }

    @Test
    void testSuccessfulAssignment(){
        assertTrue(maintenanceService.assignTeam(transport, team));

        assertEquals(TransportState.SERVICING, transport.getState());
        assertEquals(MaintenanceTeamStatus.BUSY, team.getStatus());

        assertSame(team, transport.getMaintenanceTeam());
        assertSame(transport, team.getAssignedTransport());
    }

    @Test
    void testAssignBusyTeam() {
        assertTrue(maintenanceService.assignTeam(transport, team));

        //create another docked transport
        Transport secondTransport = new Transport("T02", LocalDateTime.now().plusHours(1), 100);

        secondTransport.setState(TransportState.DOCKED);

        //attempt to assign busy team
        assertFalse(maintenanceService.assignTeam(secondTransport, team));

        assertEquals(TransportState.DOCKED, secondTransport.getState());
        assertNull(secondTransport.getMaintenanceTeam());

        assertSame(transport, team.getAssignedTransport());
        assertEquals(MaintenanceTeamStatus.BUSY, team.getStatus());
    }

    @Test
    void testAssignUndockedTransport() {
        transport.setState(TransportState.WAITING);

        assertFalse(maintenanceService.assignTeam(transport, team));

        assertEquals(TransportState.WAITING, transport.getState());
        assertEquals(MaintenanceTeamStatus.AVAILABLE, team.getStatus());

        assertNull(transport.getMaintenanceTeam());
        assertNull(team.getAssignedTransport());
    }

    @Test
    void testAssignAlreadyServicingTransport() {
        assertTrue(maintenanceService.assignTeam(transport, team));

        //register another maintenance team
        maintenanceService.registerTeam("MT02");
        MaintenanceTeam secondTeam = maintenanceService.getTeam("MT02");

        //attempt 2nd assignment
        assertFalse(maintenanceService.assignTeam(transport, secondTeam));

        assertSame(team, transport.getMaintenanceTeam());
        assertEquals(TransportState.SERVICING, transport.getState());
        assertEquals(MaintenanceTeamStatus.AVAILABLE, secondTeam.getStatus());
        assertNull(secondTeam.getAssignedTransport());
    }

    @Test
    void testSuccessfulCompletion() {
        assertTrue(maintenanceService.assignTeam(transport, team));

        assertTrue(maintenanceService.completeMaintenance(transport));

        assertEquals(TransportState.READY, transport.getState());
        assertEquals(MaintenanceTeamStatus.AVAILABLE, team.getStatus());

        assertNull(transport.getMaintenanceTeam());
        assertNull(team.getAssignedTransport());
    }

    @Test
    void testInvalidCompletion() {
        assertFalse(maintenanceService.completeMaintenance(transport));

        assertEquals(TransportState.DOCKED, transport.getState());
        assertEquals(MaintenanceTeamStatus.AVAILABLE, team.getStatus());

        assertNull(transport.getMaintenanceTeam());
        assertNull(team.getAssignedTransport());
    }

}
