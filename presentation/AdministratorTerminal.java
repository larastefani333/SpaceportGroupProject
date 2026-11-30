package presentation;

import communication.ClientConnection;
import communication.Response;
import model.EventCategory;
import model.RequestType;
import model.User;

import java.util.Arrays;
import java.util.List;

public class AdministratorTerminal extends ControlTerminal {

    public AdministratorTerminal(ClientConnection conn) {
        super(conn, "Administrator");
        initialiseOptions(EventCategory.ADMINISTRATOR);
        initialisePages();
    }

    @Override
    protected RequestType[] getOptions() {
        return Arrays.stream(RequestType.values())
            .filter(type -> type.getCategory() != EventCategory.CONNECTION)
            .toArray(RequestType[]::new);
    }

    private void displayConnectedUsers(Response response) {

        List<User> users = (List<User>) response.getData();
        StringBuilder output = new StringBuilder();
        output.append("Connected Users (").append(users.size()).append(")\n\n");

        for (User user : users) {
            output.append("Username: ").append(user.getUsername()).append("\n");
            output.append("User ID: ").append(user.getUserID()).append("\n");
            output.append("Role: ").append(user.getRole().getDisplayName()).append("\n\n");
        }
        displayOutput("Connected Users", output.toString());
    }

    @Override
    protected void displayResponse(Response response) {
        if ((response.getRequestType() == RequestType.CONNECTED_USERS_VIEWED) && response.isSuccessful()) {
            displayConnectedUsers(response);
        } else {
            super.displayResponse(response);
        }
    }
}