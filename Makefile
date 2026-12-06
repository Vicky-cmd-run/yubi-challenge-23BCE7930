MVN_FLAGS ?= -B

.PHONY: run test ui sweep clean

# Mandate #1: Single-command end-to-end build, invariant verification, and multi-seed evaluation (<15s)
run:
	@if [ ! -f src/resources/webui/index.html ] && command -v npm >/dev/null 2>&1; then \
		cd src/ui && npm ci --no-audit --no-fund && npm run build; \
	fi
	mvn $(MVN_FLAGS) test package
	@rm -f .jqwik-database
	java -Xms256m -Xmx256m -XX:+AlwaysPreTouch -XX:+UseG1GC -jar target/yubi-mm-agent.jar

# Launch Live Interactive React Execution Desk at http://localhost:8080
ui:
	@if [ ! -f src/resources/webui/index.html ] && command -v npm >/dev/null 2>&1; then \
		cd src/ui && npm ci --no-audit --no-fund && npm run build; \
	fi
	mvn $(MVN_FLAGS) -DskipTests package
	java -Xms256m -Xmx256m -XX:+AlwaysPreTouch -XX:+UseG1GC -jar target/yubi-mm-agent.jar --serve --port=8080

sweep:
	mvn $(MVN_FLAGS) -DskipTests package
	java -Xms256m -Xmx256m -XX:+AlwaysPreTouch -XX:+UseG1GC -jar target/yubi-mm-agent.jar --sweep

test:
	mvn $(MVN_FLAGS) test
	@rm -f .jqwik-database

clean:
	mvn $(MVN_FLAGS) clean
	rm -rf src/resources/webui .jqwik-database
