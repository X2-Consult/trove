package org.booklore.config.security;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;

import java.io.IOException;

/**
 * Records the address that actually opened the connection, as a request attribute.
 *
 * <p>With {@code server.forward-headers-strategy: native}, Tomcat's RemoteIpValve replaces
 * {@code getRemoteAddr()} with the client address from X-Forwarded-For when the request came through
 * a proxy. That's right for logging and rate limits, but a check of "did this come from our proxy?"
 * needs the proxy's own address, which the servlet API no longer shows. Tomcat still knows it
 * ({@code getPeerAddr()}); this hands it on.
 */
public class PeerAddressValve extends ValveBase {

    public static final String ATTRIBUTE = PeerAddressValve.class.getName() + ".peerAddr";

    public PeerAddressValve() {
        super(true);
    }

    @Override
    public void invoke(Request request, Response response) throws IOException, ServletException {
        request.setAttribute(ATTRIBUTE, request.getPeerAddr());
        getNext().invoke(request, response);
    }

    /** The connecting address; outside Tomcat (tests), the remote address. */
    public static String peerAddress(HttpServletRequest request) {
        Object peer = request.getAttribute(ATTRIBUTE);
        return peer instanceof String s ? s : request.getRemoteAddr();
    }
}
