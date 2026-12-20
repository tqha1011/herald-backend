package io.github.tqha1011.herald_backend.provider;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import io.github.tqha1011.herald_backend.notification.Channel;

public interface ProviderChannelRepository extends JpaRepository<ProviderChannel, Long> {

	Optional<ProviderChannel> findByProviderIdAndChannel(Long providerId, Channel channel);
}
