.PHONY: run test ui build clean

# Mandate #1: Single-command end-to-end build, invariant verification, and 4-regime benchmark (<15s)
run:
	@if [ ! -f src/resources/webui/index.html ] && command -v npm >/dev/null 2>&1; then \
		cd src/ui && npm ci --no-audit --no-fund && npm run build; \
	fi
	mvn -B test package
	java -Xms256m -Xmx256m -XX:+AlwaysPreTouch -XX:+UseZGC -jar target/yubi-mm-agent.jar

# Launch Live Interactive React War-Room at http://localhost:8080
ui:
	@if [ ! -f src/resources/webui/index.html ] && command -v npm >/dev/null 2>&1; then \
		cd src/ui && npm ci --no-audit --no-fund && npm run build; \
	fi
	mvn -B -DskipTests package
	java -Xms256m -Xmx256m -XX:+AlwaysPreTouch -XX:+UseZGC -jar target/yubi-mm-agent.jar --serve --port=8080

test:
	mvn -B test

clean:
	mvn -B clean
	rm -rf src/resources/webui
