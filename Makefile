COMPOSE_FILE := platform/compose.local.yaml
JAVA_SERVICE_DIR := services/payment-orchestrator-service
GO_SERVICE_DIR := services/risk-scoring-service
GO_CACHE ?= /private/tmp/paymentrisk-go-build-cache
PAYMENT_ORCHESTRATOR_IMAGE ?= payment-risk/payment-orchestrator-service:local
RISK_SCORING_IMAGE ?= payment-risk/risk-scoring-service:local
PROTO_DIR := proto
GO_PROTO_OUT := proto/gen/go
GO_BIN := $(shell go env GOPATH)/bin

.PHONY: help
help:
	@echo "Available commands:"
	@echo "  make platform-up       Start local infrastructure"
	@echo "  make platform-down     Stop local infrastructure"
	@echo "  make cdc-up            Start optional Debezium Kafka Connect"
	@echo "  make cdc-register      Register outbox CDC after Flyway migrations"
	@echo "  make cdc-status        Inspect Debezium connector status"
	@echo "  make platform-ps       Show local infrastructure containers"
	@echo "  make platform-logs     Follow local infrastructure logs"
	@echo "  make java-validate     Validate Spring Boot service"
	@echo "  make java-test         Run Spring Boot tests"
	@echo "  make go-test           Run Go tests"
	@echo "  make proto             Generate protobuf code"
	@echo "  make proto-go          Generate Go protobuf code"
	@echo "  make contract-test     Regenerate contracts and run Java and Go tests"
	@echo "  make test              Regenerate contracts and run Java and Go tests"
	@echo "  make java-run          Alias for make spring-run"
	@echo "  make spring-run        Run Spring Boot service locally"
	@echo "  make risk-run          Run Go risk scoring service locally"
	@echo "  make image-build       Build service container images"
	@echo "  make image-build-java  Build payment orchestrator image"
	@echo "  make image-build-go    Build risk scoring image"
	@echo "  make compose-config    Validate Docker Compose config"

.PHONY: platform-up
platform-up:
	docker compose -f $(COMPOSE_FILE) up -d

.PHONY: platform-down
platform-down:
	docker compose -f $(COMPOSE_FILE) --profile cdc down

.PHONY: cdc-up cdc-register cdc-status
cdc-up:
	docker compose -f $(COMPOSE_FILE) --profile cdc up -d postgres kafka connect

cdc-register:
	docker compose -f $(COMPOSE_FILE) exec -T postgres psql -v ON_ERROR_STOP=1 -U payment_risk -d payment_risk < platform/debezium/create-publication.sql
	curl --fail --silent --show-error --retry 20 --retry-all-errors --retry-delay 2 http://127.0.0.1:8083/connector-plugins > /dev/null
	curl --fail-with-body --silent --show-error -X PUT -H 'Content-Type: application/json' --data @platform/debezium/outbox-connector.json http://127.0.0.1:8083/connectors/payment-risk-outbox/config
	@echo

cdc-status:
	curl --fail --silent --show-error http://127.0.0.1:8083/connectors/payment-risk-outbox/status
	@echo

.PHONY: platform-ps
platform-ps:
	docker compose -f $(COMPOSE_FILE) ps

.PHONY: platform-logs
platform-logs:
	docker compose -f $(COMPOSE_FILE) logs -f

.PHONY: java-validate
java-validate:
	cd $(JAVA_SERVICE_DIR) && ./mvnw -DskipTests validate

.PHONY: java-test
java-test:
	cd $(JAVA_SERVICE_DIR) && ./mvnw test

.PHONY: go-test
go-test:
	cd $(GO_SERVICE_DIR) && GOCACHE=$(GO_CACHE) go test ./...

.PHONY: test
test: proto java-test go-test

.PHONY: contract-test
contract-test: proto java-test go-test

.PHONY: java-run
java-run: spring-run

.PHONY: spring-run
spring-run:
	cd $(JAVA_SERVICE_DIR) && ./mvnw spring-boot:run -Dspring-boot.run.profiles=local

.PHONY: risk-run
risk-run:
	cd $(GO_SERVICE_DIR) && GOCACHE=$(GO_CACHE) go run ./cmd/risk-scoring-service

.PHONY: proto
proto: proto-go

.PHONY: proto-go
proto-go:
	mkdir -p $(GO_PROTO_OUT)
	PATH="$(PATH):$(GO_BIN)" protoc \
		-I $(PROTO_DIR) \
		--go_out=$(GO_PROTO_OUT) \
		--go_opt=paths=source_relative \
		--go-grpc_out=$(GO_PROTO_OUT) \
		--go-grpc_opt=paths=source_relative \
		$(PROTO_DIR)/risk/v1/risk_scoring.proto

.PHONY: image-build
image-build: image-build-java image-build-go

.PHONY: image-build-java
image-build-java:
	docker build -f $(JAVA_SERVICE_DIR)/Dockerfile -t $(PAYMENT_ORCHESTRATOR_IMAGE) .

.PHONY: image-build-go
image-build-go:
	docker build -f $(GO_SERVICE_DIR)/Dockerfile -t $(RISK_SCORING_IMAGE) .

.PHONY: compose-config
compose-config:
	docker compose -f $(COMPOSE_FILE) config
