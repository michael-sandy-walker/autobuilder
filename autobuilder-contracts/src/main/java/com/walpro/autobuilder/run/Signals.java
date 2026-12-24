package com.walpro.autobuilder.run;

/** What a strategy carries from step to step and cycle to cycle: the open requests and the participation windows. */
public record Signals(RequestChannel requests, ParticipationWindows windows) {

    public Signals issue(ChannelRequest request) {
        return request == null || request.kind() == null ? this : new Signals(requests.issue(request), windows);
    }

    public Signals grant(ParticipationWindow window) {
        return window == null || window.role() == null ? this : new Signals(requests, windows.grant(window));
    }

    public Signals shrink(String role) {
        return role == null ? this : new Signals(requests, windows.shrink(role));
    }
}
