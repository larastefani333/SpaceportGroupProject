package model;

public class MaintenanceTeam {

    private final String teamID;
    private MaintenanceTeamStatus status;
    private Transport assignedTransport;

    public MaintenanceTeam(String teamID) {
        this.teamID = teamID;
        this.status = MaintenanceTeamStatus.AVAILABLE;
        this.assignedTransport = null;
    }

    public String getTeamID() {
        return teamID;
    }

    public synchronized MaintenanceTeamStatus getStatus() {
        return status;
    }

    public synchronized void setStatus(MaintenanceTeamStatus status) {
        this.status = status;
    }

    public synchronized Transport getAssignedTransport() {
        return assignedTransport;
    }

    public synchronized void setAssignedTransport(Transport transport) {
        this.assignedTransport = transport;
    }
}
