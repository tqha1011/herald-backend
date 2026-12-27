package io.github.tqha1011.herald_backend.provider;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import io.github.tqha1011.herald_backend.notification.Channel;

public interface ProviderChannelRepository extends JpaRepository<ProviderChannel, Long> {

    Optional<ProviderChannel> findByProviderIdAndChannel(Long providerId, Channel channel);

    /**
     * The integration for a provider name (e.g. {@code primary}) and channel, in one query. What the
     * worker uses to get {@code provider_channel_id} for {@code delivery_attempts}.
     */
    @Query("""
            select pc from ProviderChannel pc join Provider p on p.id = pc.providerId
            where p.name = :providerName and pc.channel = :channel
            """)
    Optional<ProviderChannel> findByProviderNameAndChannel(@Param("providerName") String providerName,
                                                           @Param("channel") Channel channel);
}
