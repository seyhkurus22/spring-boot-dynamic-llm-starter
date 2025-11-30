# Spring Boot Dynamic LLM Starter

A Spring Boot application that generates Java code with an LLM and compiles/loads it at runtime. The app can enrich prompts with current project context so generated code fits your codebase.

## Features
1. Dynamic code generation via LLM (provider\-agnostic)
2. Runtime compilation and class loading
3. Optional project context injection to the LLM
4. REST endpoints to execute dynamic tests and test cases

## Tech Stack
- Java 17
- Spring Boot 3.2.x
- Maven

## Prerequisites
1. Java 17 or newer
2. Maven 3.6+
3. An API key for your LLM provider (OpenAI or Gemini)

## Setup
1. Open in IntelliJ IDEA.
2. Create `src/main/resources/application.properties` with:
   llm.provider=openai
   llm.api.key=your\-api\-key
   server.port=8080

   Provider options:
    - `llm.provider=openai` with `gpt-4o` (default)
    - `llm.provider=gemini` with models like `gemini-2.5-flash`

3. Build:
   mvn clean install

4. Run:
   mvn spring\-boot:run

## Provider Configuration

### OpenAI (default)
- Model: `gpt-4o`
- Required:
  llm.provider=openai
  llm.api.key=sk\-...
  llm.openai.model=gpt\-4o
  llm.openai.baseUrl=https://api.openai.com/v1

### Gemini
- Common stable models: `gemini-2.5-flash`, `gemini-2.5-pro-preview-03-25`
- Required:
  llm.provider=gemini
  llm.api.key=ai\-...
  llm.gemini.model=gemini\-2\.5\-flash
  llm.gemini.baseUrl=https://generativelanguage.googleapis.com/v1beta

To verify Gemini model access:
- List models:
  curl "https://generativelanguage.googleapis.com/v1beta/models?key=YOUR_GEMINI_API_KEY"

## API

### Execute a Dynamic Test
- Endpoint: `POST /api/experiments/test`
- Description: Invokes a method on a dynamically loaded class and compares the result to the expected value.
- Request body:
  {
  "fullClassName": "com.example.llmdyn.EmailValidator",
  "methodName": "isValid",
  "args": ["user@example.com"],
  "expectedResult": true
  }
- Example (Linux):
  curl \-X POST http://localhost:8080/api/experiments/test \
  \-H "Content\-Type: application/json" \
  \-d '{"fullClassName":"com.example.llmdyn.EmailValidator","methodName":"isValid","args":["user@example.com"],"expectedResult":true}'

### Execute All Test Cases
- Endpoint: `GET /api/experiments/test-cases/execute`
- Description: Runs all test case files found under `src/main/resources/test-cases/`.
- Example (Linux):
  curl \-s http://localhost:8080/api/experiments/test\-cases/execute | jq

### Execute a Single Test Case
- Endpoint: `GET /api/experiments/test-cases/execute/{fileName}`
- Description: Runs the specified test case file and returns a summary.
- Path variable:
    - `fileName`: name of a test case descriptor under `src/main/resources/test-cases/`
- Response:
    - `passed`: number of passed tests
    - `failed`: number of failed tests
    - `details`: full `TestCaseResult` object
- Example (Linux):
  curl \-s http://localhost:8080/api/experiments/test\-cases/execute/sample\-tests.json | jq

## How It Works
1. Controller exposes endpoints for dynamic test execution and test case runs.
2. `DynamicTestExecutionService` loads classes and invokes methods at runtime.
3. `TestCaseExecutorService` discovers and executes test case descriptors from resources.
4. Optional `ProjectContextService` can be used to enrich prompts in LLM\-driven flows.

## Key Components
- `DynamicTestExecutionService` \- executes methods and validates outputs.
- `TestCaseExecutorService` \- runs test cases from resource files.
- `ExperimentController` \- REST API to trigger tests and test cases.
- `DynamicCodeExecutor` \- compiles Java at runtime and loads classes.
- `ProjectContextService` (optional) \- aggregates project structure and source context.

## Configuration
- `llm.provider` \- `openai` or `gemini`
- `llm.api.key` \- provider API key
- `server.port` \- optional server port override
- Logging:
  logging.level.com.example.llmdyn=DEBUG

## Troubleshooting
1. Dependency alignment: use `spring-boot-starter-parent` in `pom.xml`.
2. Java version: set compiler source/target to `17`.
3. Provider errors:
    - OpenAI: verify `llm.api.key` and `llm.openai.model`.
    - Gemini: verify `llm.api.key`, `llm.gemini.model`, and list available models via `v1beta`.
4. Runtime compilation failures: ensure generated class and method signatures are correct and check compile/runtime errors in the response.

## Security
- Do not commit API keys.
- Treat LLM\-generated code as untrusted; validate inputs and consider sandboxing for production.

## License
See the repository for license details.

### Install Ollama (Optional for local models)
**Linux/macOS:**
curl \-fsSL https://ollama.ai/install.sh | sh
ollama pull deepseek\-coder:6.7b
