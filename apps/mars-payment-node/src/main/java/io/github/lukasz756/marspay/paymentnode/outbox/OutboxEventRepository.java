package io.github.lukasz756.marspay.paymentnode.outbox;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {
}