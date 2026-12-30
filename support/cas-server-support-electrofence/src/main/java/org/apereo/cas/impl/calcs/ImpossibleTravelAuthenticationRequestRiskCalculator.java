package org.apereo.cas.impl.calcs;

import module java.base;
import org.apereo.cas.api.AuthenticationRequestRiskCalculator;
import org.apereo.cas.api.AuthenticationRiskScore;
import org.apereo.cas.authentication.Authentication;
import org.apereo.cas.authentication.adaptive.geo.GeoLocationRequest;
import org.apereo.cas.authentication.adaptive.geo.GeoLocationService;
import org.apereo.cas.configuration.CasConfigurationProperties;
import org.apereo.cas.services.RegisteredService;
import org.apereo.cas.support.events.CasEventRepository;
import org.apereo.cas.support.events.dao.CasEvent;
import org.apereo.cas.support.events.ticket.CasTicketGrantingTicketCreatedEvent;
import org.apereo.cas.util.http.HttpRequestUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.apereo.inspektr.common.web.ClientInfo;
import org.jspecify.annotations.Nullable;

/**
 * This is {@link ImpossibleTravelAuthenticationRequestRiskCalculator}, which considers an authentication attempt risky
 * when the user would have had to travel faster than the configured maximum speed to get from the location of their
 * most recent earlier authentication to the location of this attempt. The distance is measured along the surface of
 * the earth, and moves shorter than the configured minimum distance are ignored, as locations derived from IP addresses
 * are imprecise. An attempt with no earlier located authentication, or whose own location is unknown, cannot be judged
 * and gets the lowest risk score; the other calculators judge such attempts. Unless configured otherwise, impossible
 * travel is decisive: the evaluator considers the attempt risky whatever the other calculators score.
 *
 * @author Misagh Moayyed
 * @since 8.2.0
 */
@Slf4j
@RequiredArgsConstructor
public class ImpossibleTravelAuthenticationRequestRiskCalculator implements AuthenticationRequestRiskCalculator {
    private static final double EARTH_RADIUS_IN_KILOMETERS = 6371.0088;

    private static final double MILLISECONDS_PER_HOUR = 3_600_000D;

    private static final double MAXIMUM_LATITUDE = 90;

    private static final double MAXIMUM_LONGITUDE = 180;

    private final CasEventRepository casEventRepository;

    private final CasConfigurationProperties casProperties;

    private final @Nullable GeoLocationService geoLocationService;

    /**
     * Calculate the risk score of the attempt from the speed of travel since the most recent earlier authentication
     * event of the user that has a location, among the events of the recent history.
     *
     * @param authentication the authentication of the attempt, whose date is the time of the attempt
     * @param service        the registered service
     * @param clientInfo     the client info, whose browser location or IP address locates the attempt
     * @return the highest risk score, decisive unless configured otherwise, when the travel is impossible; else the lowest
     */
    @Override
    public AuthenticationRiskScore calculate(final Authentication authentication,
                                             final RegisteredService service,
                                             final ClientInfo clientInfo) {
        val properties = casProperties.getAuthn().getAdaptive().getRisk();
        val current = locate(clientInfo);
        if (current == null) {
            LOGGER.debug("Location of the authentication attempt by [{}] is unknown", authentication.getPrincipal().getId());
            return AuthenticationRiskScore.lowestRiskScore().withClientInfo(clientInfo);
        }
        val attemptedAt = authentication.getAuthenticationDate().toInstant();
        val since = ZonedDateTime.now(ZoneOffset.UTC).minusDays(properties.getCore().getDaysInRecentHistory());
        val previous = casEventRepository.getEventsOfTypeForPrincipal(CasTicketGrantingTicketCreatedEvent.class.getName(),
                authentication.getPrincipal().getId(), since)
            .filter(event -> event.getCreationTime() != null && toCoordinates(event.getGeoLocation()) != null)
            .max(Comparator.comparing(CasEvent::getCreationTime));
        if (previous.isEmpty()) {
            LOGGER.debug("No earlier authentication event with a location is found for [{}]", authentication.getPrincipal().getId());
            return AuthenticationRiskScore.lowestRiskScore().withClientInfo(clientInfo);
        }
        val event = previous.get();
        val distance = distanceInKilometers(Objects.requireNonNull(toCoordinates(event.getGeoLocation())), current);
        val impossibleTravel = properties.getImpossibleTravel();
        if (distance < impossibleTravel.getMinimumDistance()) {
            LOGGER.debug("Distance of [{}] km since the last authentication is below the minimum distance", distance);
            return AuthenticationRiskScore.lowestRiskScore().withClientInfo(clientInfo);
        }
        val elapsed = Duration.between(event.getCreationTime(), attemptedAt).toMillis();
        val speed = elapsed > 0 ? distance / (elapsed / MILLISECONDS_PER_HOUR) : Double.POSITIVE_INFINITY;
        LOGGER.debug("Travel of [{}] km in [{}] ms since the last authentication is [{}] km/h", distance, elapsed, speed);
        if (speed > impossibleTravel.getMaximumSpeed()) {
            LOGGER.info("Authentication attempt by [{}] needs travel at [{}] km/h, above the maximum of [{}] km/h",
                authentication.getPrincipal().getId(), Math.round(speed), impossibleTravel.getMaximumSpeed());
            return AuthenticationRiskScore.highestRiskScore().withClientInfo(clientInfo).withDecisive(impossibleTravel.isDecisive());
        }
        return AuthenticationRiskScore.lowestRiskScore().withClientInfo(clientInfo);
    }

    /**
     * Locate the attempt by the location the browser reported, or else by its IP address when a geolocation service is
     * available.
     *
     * @param clientInfo the client info
     * @return the latitude and longitude, or null when unknown
     */
    protected double @Nullable [] locate(final ClientInfo clientInfo) {
        val reported = toCoordinates(HttpRequestUtils.getHttpServletRequestGeoLocation(StringUtils.defaultString(clientInfo.getGeoLocation())));
        if (reported != null || geoLocationService == null || StringUtils.isBlank(clientInfo.getClientIpAddress())) {
            return reported;
        }
        val response = geoLocationService.locate(clientInfo.getClientIpAddress());
        return response != null ? toCoordinates(new GeoLocationRequest(response.getLatitude(), response.getLongitude())) : null;
    }

    /**
     * The latitude and longitude of a location, when both are numbers within range and the location is not the
     * origin, which geolocation services answer for addresses they cannot place.
     *
     * @param location the location
     * @return the latitude and longitude, or null
     */
    protected static double @Nullable [] toCoordinates(final GeoLocationRequest location) {
        if (!NumberUtils.isParsable(location.getLatitude()) || !NumberUtils.isParsable(location.getLongitude())) {
            return null;
        }
        val latitude = Double.parseDouble(location.getLatitude());
        val longitude = Double.parseDouble(location.getLongitude());
        if (Math.abs(latitude) > MAXIMUM_LATITUDE || Math.abs(longitude) > MAXIMUM_LONGITUDE || (latitude == 0 && longitude == 0)) {
            return null;
        }
        return new double[]{latitude, longitude};
    }

    /**
     * The great-circle distance between two locations, by the haversine formula.
     *
     * @param from the latitude and longitude of the first location
     * @param to   the latitude and longitude of the second location
     * @return the distance in kilometers
     */
    protected static double distanceInKilometers(final double[] from, final double[] to) {
        val latitudeDelta = Math.toRadians(to[0] - from[0]);
        val longitudeDelta = Math.toRadians(to[1] - from[1]);
        val haversine = Math.pow(Math.sin(latitudeDelta / 2), 2)
            + Math.cos(Math.toRadians(from[0])) * Math.cos(Math.toRadians(to[0])) * Math.pow(Math.sin(longitudeDelta / 2), 2);
        return 2 * EARTH_RADIUS_IN_KILOMETERS * Math.asin(Math.min(1, Math.sqrt(haversine)));
    }

    @Override
    public String getName() {
        return "impossibleTravel";
    }

    @Override
    public double getWeight() {
        return casProperties.getAuthn().getAdaptive().getRisk().getImpossibleTravel().getWeight();
    }
}
