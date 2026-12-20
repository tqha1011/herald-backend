package io.github.tqha1011.herald_backend.provider;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import io.github.tqha1011.herald_backend.notification.Channel;

public interface ProviderRepository extends JpaRepository<Provider, Long> {

	Optional<Provider> findByName(String name);

	List<Provider> findByChannelAndEnabledTrueOrderByNameAsc(Channel channel);
}
