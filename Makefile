.PHONY: setup doctor android-apk android-install helper-test backend-test backend-lint firmware-host-test compose-validate verify up down logs

setup:
	./scripts/setup-backend.sh

doctor:
	./scripts/preflight.sh all

android-apk:
	./scripts/build-android.sh

android-install:
	./scripts/build-android.sh --install

helper-test:
	./scripts/tests/test_helpers.sh

backend-test:
	cd backend && pytest

backend-lint:
	cd backend && ruff check . ../scripts

firmware-host-test:
	cc -std=c11 -Wall -Wextra -Werror -D_POSIX_C_SOURCE=200809L \
		-I firmware/host_test/include -I firmware/main \
		firmware/main/mnemo_protocol.c firmware/host_test/test_protocol.c \
		-o /tmp/mnemo-protocol-test
	/tmp/mnemo-protocol-test
	cc -std=c11 -Wall -Wextra -Werror -D_POSIX_C_SOURCE=200809L \
		-I firmware/host_test/include -I firmware/main \
		firmware/main/ogg_opus.c firmware/host_test/test_ogg_opus.c \
		-o /tmp/mnemo-ogg-test
	/tmp/mnemo-ogg-test

compose-validate:
	MNEMO_ENV_FILE=.env.example docker compose --env-file .env.example \
		config --no-env-resolution --quiet
	MNEMO_ENV_FILE=.env.example docker compose --env-file .env.example \
		--profile speech --profile llm \
		config --no-env-resolution --quiet

verify: helper-test backend-lint backend-test firmware-host-test compose-validate

up:
	docker compose up --build -d

down:
	docker compose down

logs:
	docker compose logs -f api worker
