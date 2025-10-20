# Spring Boot Dynamic LLM Starter

A Spring Boot application that generates Java code with an LLM and compiles/loads it at runtime. The LLM call uses OpenAI `gpt-4o`. The app can enrich prompts with current project context so generated code fits your codebase.

## Features

1. Dynamic code generation via LLM
2. Runtime compilation and class loading
3. Optional project context injection to the LLM
4. REST endpoint to request code generation and registration

## Tech Stack

- Java 17
- Spring Boot 3.2.x
- Maven

## Prerequisites

1. Java 17 or newer
2. Maven 3.6+
3. An OpenAI API key

## Setup

1. Clone the repository and open it in IntelliJ IDEA.
2. Create `src/main/resources/application.properties` with:

       llm.api.key=your-openai-api-key
       server.port=8080

3. Build:

       mvn clean install

4. Run:

       mvn spring-boot:run

## API

Endpoint:

- `POST /api/experiment/run`

Request body:

    {
      "fullClassName": "com.example.llmdyn.GeneratedService",
      "prompt": "Create a Spring service that validates email addresses"
    }

Example curl:

    curl -X POST http://localhost:8080/api/experiments/run \
      -H "Content-Type: application/json" \
      -d '{"fullClassName":"com.example.llmdyn.EmailValidator","prompt":"Create a Spring service with a method to validate email format using regex"}'

Response:

    { "result": "Class compiled and registered successfully" }

## How It Works

1. The controller receives `fullClassName` and `prompt`.
2. The prompt can be enriched with project context (structure, dependencies, and source snippets).
3. `LLMService` calls OpenAI Chat Completions (`gpt-4o`) with a system prompt for Spring Boot expertise.
4. The generated Java source is compiled at runtime and the class is loaded/registered in the running app.

## Key Components

- `LLMService` \- wraps HTTP calls to OpenAI and escapes JSON payloads.
- `DynamicCodeExecutor` \- compiles Java at runtime and loads classes.
- `ExperimentController` \- REST API to trigger code generation/registration.
- `ProjectContextService` (optional) \- aggregates project structure, dependencies (`pom.xml`), and source files to provide context to the LLM.

## Configuration

- `llm.api.key` \- OpenAI API key.
- `server.port` \- optional server port override.
- Logging example:

      logging.level.com.example.llmdyn=DEBUG

## Troubleshooting

1. Maven dependency versions error: ensure the `pom.xml` uses Spring Boot parent (`spring-boot-starter-parent`) so Spring dependencies do not require explicit versions.
2. Java version: set compiler source/target to `17`.
3. OpenAI errors: verify `llm.api.key` is set and valid; check network egress.
4. Runtime compilation failures: inspect the response body for compile errors and ensure the generated class name matches `fullClassName`.

## Security

- Do not commit API keys.
- Treat LLM\-generated code as untrusted; validate inputs and consider sandboxing for production.

## License

See the repository for license details.


###  Install Ollama (Recommended for Free Usage)

**Linux/macOS:**
```bash
curl -fsSL https://ollama.ai/install.sh | sh
ollama pull deepseek-coder:6.7b