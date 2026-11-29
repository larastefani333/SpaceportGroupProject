package model;

public class DockingBay {

    private final String bayID;
    private DockingBayStatus status;
    private Transport assignedTransport;

    public DockingBay(String bayID) {
        this.bayID = bayID;
        this.status = DockingBayStatus.AVAILABLE;
        this.assignedTransport = null;
    }

    public String getBayID() {
        return bayID;
    }

    public synchronized DockingBayStatus getStatus() {
        return status;
    }

    public synchronized void setStatus(DockingBayStatus status) {
        this.status = status;
    }

    public synchronized Transport getAssignedTransport() {
        return assignedTransport;
    }

    public synchronized void setAssignedTransport(Transport transport) {
        this.assignedTransport = transport;
    }
}
