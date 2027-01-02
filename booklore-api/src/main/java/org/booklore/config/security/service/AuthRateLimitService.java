package org.booklore.config.security.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.booklore.exception.ApiError;
import org.booklore.model.enums.AuditAction;
import org.booklore.service.audit.AuditService;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Limits password guessing on every endpoint that takes a password: the web login, password
 * changes, and the OPDS, Komga and KOReader logins (counted separately, by {@link Realm}).
 *
 * <p>Three counters, each over a 15-minute window from the first failure:
 * <ul>
 *   <li>per address and username, {@value #MAX_ATTEMPTS_PER_IP_AND_USER}: the usual typo case;</li>
 *   <li>per address, {@value #MAX_ATTEMPTS_PER_IP}, whatever the username: one address guessing at many accounts;</li>
 *   <li>per username, {@value #MAX_ATTEMPTS_PER_USER}, from anywhere: many addresses guessing at one account.</li>
 * </ul>
 * An IPv6 address counts as its /64, since one client usually has a whole /64 to rotate through.
 *
 * <p>How it resists the obvious ways round it:
 * <ul>
 *   <li><b>Parallel guesses.</b> An attempt is counted <em>before</em> the password is checked
 *       ({@link #begin}), so a burst of simultaneous requests can't all see a count of zero.</li>
 *   <li><b>Locking the owner out.</b> The per-username counter isn't applied to an address the
 *       user has signed in from successfully (remembered for 30 days), so strangers who exhaust it
 *       from elsewhere don't lock the owner out of their usual address. A success never clears it,
 *       so the owner's own logins (an OPDS reader sends credentials with every request) don't
 *       reset the guesses others have made.</li>
 *   <li><b>A device stuck on an old password.</b> The same wrong credential sent again (an e-reader
 *       retrying, a page of thumbnails each carrying it) counts once, so one misconfigured device
 *       doesn't use up its address's allowance for everyone behind the same NAT.</li>
 *   <li><b>Memory.</b> Usernames and credentials appear in keys only as fixed-length hashes, so
 *       huge usernames can't fill the heap.</li>
 * </ul>
 */
@Slf4j
@Service
public class AuthRateLimitService {

    public enum Realm {
        LOGIN("login"),
        OPDS("opds"),
        KOREADER("koreader");

        private final String key;

        Realm(String key) {
            this.key = key;
        }
    }

    static final int MAX_ATTEMPTS_PER_IP_AND_USER = 5;
    static final int MAX_ATTEMPTS_PER_IP = 10;
    static final int MAX_ATTEMPTS_PER_USER = 50;
    // Repeats of an already-counted credential aren't guesses, but each still costs a BCrypt check;
    // this caps how many an address can make in a window.
    static final int MAX_REPEATS_PER_IP = 200;
    static final int MAX_REFRESH_ATTEMPTS = 5;

    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final Duration KNOWN_ADDRESS_TTL = Duration.ofDays(30);
    private static final int MAX_LOGGED_USERNAME = 64;
    private static final Pattern LITERAL_IP = Pattern.compile("^[0-9a-fA-F:.]+(%[\\w.\\-]+)?$");

    private final Cache<String, AtomicInteger> attemptCache;
    private enum CredentialState { PENDING, FAILED }

    // Credentials already counted in this window (realm + user + secret, as an HMAC): being checked
    // right now, or checked and found wrong.
    private final Cache<String, CredentialState> countedCredentials;
    // Addresses each user has signed in from: realm + user + address.
    private final Cache<String, Boolean> knownAddresses;
    // One audit entry per address and realm per window, not one per refused request.
    private final Cache<String, Boolean> auditedRefusals;
    private final AuditService auditService;
    private final byte[] credentialKey = new byte[32];

    public AuthRateLimitService(AuditService auditService) {
        this.auditService = auditService;
        this.attemptCache = Caffeine.newBuilder().maximumSize(100_000).expireAfterWrite(WINDOW).build();
        this.countedCredentials = Caffeine.newBuilder().maximumSize(100_000).expireAfterWrite(WINDOW).build();
        this.knownAddresses = Caffeine.newBuilder().maximumSize(20_000).expireAfterWrite(KNOWN_ADDRESS_TTL).build();
        this.auditedRefusals = Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(WINDOW).build();
        new SecureRandom().nextBytes(credentialKey);
    }

    /**
     * One password check. Call {@link Attempt#isRefused()} first: if refused, don't check the
     * password at all. Otherwise check it and report the result with {@link Attempt#succeeded()}
     * or {@link Attempt#failed()}.
     *
     * @param secret the presented password (or KOReader key); used only to recognise a repeat of
     *               the same credential, never stored. May be null.
     */
    public Attempt begin(Realm realm, String ip, String username, String secret) {
        String user = hash(normalizeUsername(username));
        String address = addressKey(ip);
        boolean knownAddress = knownAddresses.getIfPresent(knownKey(realm, user, address)) != null;

        String credential = secret == null ? null : credentialKey(realm, user, secret);
        CredentialState previous = credential == null ? null
                : countedCredentials.asMap().putIfAbsent(credential, CredentialState.PENDING);
        if (previous != null) {
            // This exact credential has already been counted, or is being right now by a parallel
            // request (a page of thumbnails, each carrying the same login). Checking it again tells
            // an attacker nothing new, so it isn't counted again. Once the limit is reached it's
            // refused without the password being checked, and repeats of one already found wrong
            // have a budget of their own, since each still costs a BCrypt check.
            boolean overRepeatBudget = previous == CredentialState.FAILED
                    && increment(repeatKey(realm, address)) > MAX_REPEATS_PER_IP;
            if (isLimited(realm, address, user, knownAddress) || overRepeatBudget) {
                refused(realm, ip, username);
                return new Attempt(this, realm, user, address, null, false, false, true);
            }
            return new Attempt(this, realm, user, address, credential, false, false, false);
        }

        int perIpUser = increment(ipUserKey(realm, address, user));
        int perIp = increment(ipKey(realm, address));
        int perUser = knownAddress ? 0 : increment(userKey(realm, user));
        if (perIpUser > MAX_ATTEMPTS_PER_IP_AND_USER || perIp > MAX_ATTEMPTS_PER_IP || perUser > MAX_ATTEMPTS_PER_USER) {
            // Refused attempts don't count: otherwise someone already stopped by the per-address
            // limits could keep pushing the per-username count up and lock the owner out.
            decrement(ipUserKey(realm, address, user));
            decrement(ipKey(realm, address));
            if (!knownAddress) {
                decrement(userKey(realm, user));
            }
            if (credential != null) {
                countedCredentials.invalidate(credential);
            }
            refused(realm, ip, username);
            return new Attempt(this, realm, user, address, null, false, false, true);
        }
        return new Attempt(this, realm, user, address, credential, true, !knownAddress, false);
    }

    /** Like {@link #begin}, throwing {@code RATE_LIMITED} instead of returning a refused attempt. */
    public Attempt beginOrThrow(Realm realm, String ip, String username, String secret) {
        Attempt attempt = begin(realm, ip, username, secret);
        if (attempt.isRefused()) {
            throw ApiError.RATE_LIMITED.createException();
        }
        return attempt;
    }

    public static final class Attempt {
        private final AuthRateLimitService service;
        private final Realm realm;
        private final String user;
        private final String address;
        private final String credential;
        private final boolean counted;
        private final boolean countedForUser;
        private final boolean refused;
        private boolean finished;

        private Attempt(AuthRateLimitService service, Realm realm, String user, String address, String credential,
                        boolean counted, boolean countedForUser, boolean refused) {
            this.service = service;
            this.realm = realm;
            this.user = user;
            this.address = address;
            this.credential = credential;
            this.counted = counted;
            this.countedForUser = countedForUser;
            this.refused = refused;
            this.finished = refused;
        }

        public boolean isRefused() {
            return refused;
        }

        /** The password was right: the attempt didn't count, and this address is now known for the user. */
        public void succeeded() {
            if (release()) {
                service.knownAddresses.put(knownKey(realm, user, address), Boolean.TRUE);
            }
        }

        /** The password was never checked (e.g. a disabled account): as if the attempt hadn't been made. */
        public void abandoned() {
            release();
        }

        private boolean release() {
            if (finished) {
                return false;
            }
            finished = true;
            if (counted) {
                // The typo counter for this user here starts again; the others just lose this attempt,
                // so strangers' failures elsewhere still stand.
                service.attemptCache.invalidate(ipUserKey(realm, address, user));
                service.decrement(ipKey(realm, address));
                if (countedForUser) {
                    service.decrement(userKey(realm, user));
                }
            }
            if (credential != null) {
                service.countedCredentials.invalidate(credential);
            }
            return true;
        }

        /** The password was wrong: the attempt stays counted, and repeats of it aren't counted again. */
        public void failed() {
            if (finished) {
                return;
            }
            finished = true;
            if (credential != null) {
                service.countedCredentials.put(credential, CredentialState.FAILED);
            }
        }
    }

    // --- Refresh token rate limiting ---

    public void checkRefreshRateLimit(String ip) {
        if (count("refresh:" + addressKey(ip)) >= MAX_REFRESH_ATTEMPTS) {
            if (auditedRefusals.asMap().putIfAbsent("refresh:" + addressKey(ip), Boolean.TRUE) == null) {
                auditService.log(AuditAction.REFRESH_RATE_LIMITED, "Refresh rate limited for IP: " + ip);
            }
            throw ApiError.RATE_LIMITED.createException();
        }
    }

    public void recordFailedRefreshAttempt(String ip) {
        increment("refresh:" + addressKey(ip));
    }

    public void resetRefreshAttempts(String ip) {
        attemptCache.invalidate("refresh:" + addressKey(ip));
    }

    // --- Shared internals ---

    private boolean isLimited(Realm realm, String address, String user, boolean knownAddress) {
        return count(ipUserKey(realm, address, user)) >= MAX_ATTEMPTS_PER_IP_AND_USER
                || count(ipKey(realm, address)) >= MAX_ATTEMPTS_PER_IP
                || (!knownAddress && count(userKey(realm, user)) >= MAX_ATTEMPTS_PER_USER);
    }

    private void refused(Realm realm, String ip, String username) {
        if (auditedRefusals.asMap().putIfAbsent(realm.key + ":" + addressKey(ip), Boolean.TRUE) == null) {
            auditService.log(AuditAction.LOGIN_RATE_LIMITED,
                    "Sign-in rate limited (" + realm.key + ") for IP " + ip + ", username " + loggableUsername(username));
        }
    }

    private static String ipUserKey(Realm realm, String address, String user) {
        return realm.key + ":ip-user:" + address + ":" + user;
    }

    private static String ipKey(Realm realm, String address) {
        return realm.key + ":ip:" + address;
    }

    private static String userKey(Realm realm, String user) {
        return realm.key + ":user:" + user;
    }

    private static String repeatKey(Realm realm, String address) {
        return realm.key + ":repeat:" + address;
    }

    private static String knownKey(Realm realm, String user, String address) {
        return realm.key + ":" + user + ":" + address;
    }

    private int count(String key) {
        AtomicInteger attempts = attemptCache.getIfPresent(key);
        return attempts == null ? 0 : attempts.get();
    }

    private int increment(String key) {
        return attemptCache.get(key, k -> new AtomicInteger(0)).incrementAndGet();
    }

    private void decrement(String key) {
        AtomicInteger attempts = attemptCache.getIfPresent(key);
        if (attempts != null) {
            attempts.updateAndGet(n -> Math.max(0, n - 1));
        }
    }

    /**
     * The address a counter is kept for: an IPv4 address as is, an IPv6 address as its /64.
     * Anything that isn't a literal address is hashed, so it can't be made arbitrarily long.
     */
    static String addressKey(String ip) {
        if (ip == null || ip.isEmpty()) {
            return "unknown";
        }
        if (!LITERAL_IP.matcher(ip).matches()) {
            return "h:" + hash(ip);
        }
        String literal = ip.contains("%") ? ip.substring(0, ip.indexOf('%')) : ip;
        try {
            // ofLiteral, not getByName: a string such as "dead.beef.cafe" passes the pattern above, and
            // getByName would look it up in DNS on every attempt.
            byte[] bytes = InetAddress.ofLiteral(literal).getAddress();
            if (bytes.length == 16) {
                return "v6:" + HexFormat.of().formatHex(bytes, 0, 8) + "::/64";
            }
            return InetAddress.getByAddress(bytes).getHostAddress();
        } catch (Exception e) {
            return "h:" + hash(ip);
        }
    }

    private String credentialKey(Realm realm, String user, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(credentialKey, "HmacSHA256"));
            mac.update((realm.key + ":" + user + ":").getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(mac.doFinal(secret.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 not available", e);
        }
    }

    private static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    private static String normalizeUsername(String username) {
        return username != null ? username.trim().toLowerCase(Locale.ROOT) : "";
    }

    /** A username fit for a log line or audit entry: trimmed to a sane length, control characters dropped. */
    public static String loggableUsername(String username) {
        if (username == null) {
            return "";
        }
        String clean = username.replaceAll("\\p{Cntrl}", "?");
        return clean.length() > MAX_LOGGED_USERNAME ? clean.substring(0, MAX_LOGGED_USERNAME) + "…" : clean;
    }
}
