package io.github.lukasz756.marspay.relay.message;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Optional;

@Service
public class RelayDeliveryService {

    private final RelayClaimRepository claimRepository;

    RelayDeliveryService(RelayClaimRepository claimRepository) {
        this.claimRepository = claimRepository;
    }

    @Transactional
    public Optional<ClaimedRelayMessage> claimNext(String workerId, Duration lease) {
        return claimRepository.claimNext(workerId, lease);
    }

    @Transactional
    public boolean markDelivered(String workerId, ClaimedRelayMessage claim) {
        return claimRepository.markDelivered(
                claim.message().eventId(), workerId, claim.claimToken());
    }

    @Transactional
    public boolean recordFailedAttempt(
            String workerId,
            ClaimedRelayMessage claim,
            String error,
            long retrySeconds,
            int maxAttempts
    ) {
        return claimRepository.recordFailedAttempt(
                claim.message().eventId(), workerId, claim.claimToken(),
                error, retrySeconds, maxAttempts);
    }
}