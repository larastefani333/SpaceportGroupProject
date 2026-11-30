package infrastructure;

import java.util.List;
import java.util.Map;

import model.RequestType;
import model.Transport;
import service.DockingService;
import service.EventManager;
import service.TransportService;

public class DepartureScheduler implements Runnable {

    private final TransportService transportService;
    private final DockingService dockingService;
    private final EventManager eventManager;
    private final long pollingIntervalMillis;

    private volatile boolean running = false;
    private volatile boolean finished = true;
    private Thread thread;

    public DepartureScheduler(TransportService transportService, DockingService dockingService, EventManager eventmanager, long pollingIntervalMillis) {
        this.transportService = transportService;
        this.dockingService = dockingService;
        this.eventManager = eventmanager;
        this.pollingIntervalMillis = pollingIntervalMillis;
    }

    public synchronized void start() {
        if (running) {
            return;
        }
        running = true;
        finished = false;
        thread = new Thread(this, "DepartureScheduler");
        thread.start();
    }

    public synchronized void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
        }
    }

    public void stopAndWait() {
        stop();
        while (!finished) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    @Override
    public void run() {
        try {
            while (running && !Thread.currentThread().isInterrupted()) {
                try {
                    checkScheduledDepartures();
                } catch (RuntimeException e) {
                    System.err.println("Departure check failed: " + e);
                }
                try {
                    Thread.sleep(pollingIntervalMillis);
                } catch (InterruptedException e) {
                    return;
                }
            }
        } finally {
            finished = true;
        }
    }

    public void checkScheduledDepartures() {
        List<Transport> readyToDepart = transportService.getReadyTransports();
        for (Transport transport : readyToDepart) {
            if (dockingService.processDeparture(transport) && eventManager != null) {
                eventManager.createSystemEvent(RequestType.TRANSPORT_DEPARTED,
                        Map.of("transportID", transport.getTransportID()));
            }
        }
    }

}
