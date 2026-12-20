package io.github.tqha1011.herald_backend.provider;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface ProviderRepository extends JpaRepository<Provider, Long> {

	Optional<Provider> findByName(String name);
}
