# Spring Boot Dynamic LLM Starter

A Spring Boot application that generates Java code dynamically using LLMs and compiles/loads it at runtime. The system automatically generates JPA entities, repositories, services, and controllers based on natural language prompts, then validates them against test cases.

## Features
1. **Dynamic Code Generation** - Generate complete Spring Boot components (entities, repositories, services, controllers) from natural language prompts
2. **Multiple LLM Provider Support** - OpenAI (GPT-4), Google Gemini, and local Ollama models
3. **Runtime Compilation & Class Loading** - Compile and load generated Java code at runtime without restart
4. **Prompt Profile Toggle** - Choose `ENHANCED` or `SIMPLE` prompt style per run
5. **Optional Project Context Injection** - Include/exclude project context at runtime
6. **Automated Test Execution** - YAML-based test cases with automatic validation
7. **Database Integration** - PostgreSQL with JPA/Hibernate for dynamic entity persistence
8. **Batch Test Runner + Failure Taxonomy** - Execute all test cases and report first-failure distribution (Table 2)

## Tech Stack
- Java 17
- Spring Boot 3.2.0
- PostgreSQL 
- JPA/Hibernate
- Maven
- Jackson (JSON processing)
- SnakeYAML (test case parsing)

## Prerequisites
1. Java 17 or newer
2. Maven 3.6+
3. PostgreSQL database
4. An API key for your LLM provider (OpenAI, Gemini, or local Ollama)

## Setup

### 1. Database Setup
Create a PostgreSQL database:
```bash
createdb postgres
# Or use your existing PostgreSQL database
```

### 2. Configuration
Create `src/main/resources/application.yml`:
```yaml
llm:
  provider: chatgpt  # Options: chatgpt, gemini, ollama
  api:
    key: YOUR_API_KEY_HERE

  providers:
    openai:
      api-key: ${OPENAI_API_KEY}
      base-url: https://api.openai.com/v1
      model: gpt-4
      temperature: 0.1
    
    gemini:
      api-key: ${GEMINI_API_KEY}
      base-url: https://generativelanguage.googleapis.com/v1beta
      model: gemini-2.5-flash
      temperature: 0.1
    
    ollama:
      base-url: http://localhost:11434
      model: deepseek-coder:6.7b
      temperature: 0.1
      max-tokens: 2048

spring:
  datasource:
    url: jdbc:postgresql://localhost:5432/postgres
    username: postgres
    password: YOUR_PASSWORD
    driver-class-name: org.postgresql.Driver
  
  jpa:
    hibernate:
      ddl-auto: update
    show-sql: true

dynamic:
  compile:
    output: ./generated-classes

testcases:
  dir: src/main/resources/test-cases  # or passed-test-cases

server:
  port: 8080
```

### 3. Environment Variables (Optional)
Set API keys as environment variables:
```bash
export OPENAI_API_KEY=sk-...
export GEMINI_API_KEY=ai-...
export POSTGRES_PASSWORD=yourpassword
```

### 4. Build and Run
```bash
mvn clean install
mvn spring-boot:run
```

## LLM Provider Configuration

### OpenAI (ChatGPT)
Default model: `gpt-4`

```yaml
llm:
  provider: chatgpt
  providers:
    openai:
      api-key: ${OPENAI_API_KEY}
      base-url: https://api.openai.com/v1
      model: gpt-4
      temperature: 0.1
```

### Google Gemini
Common models: `gemini-2.5-flash`, `gemini-2.5-pro-preview-03-25`

```yaml
llm:
  provider: gemini
  providers:
    gemini:
      api-key: ${GEMINI_API_KEY}
      base-url: https://generativelanguage.googleapis.com/v1beta
      model: gemini-2.5-flash
      temperature: 0.1
```

To verify Gemini model access:
```bash
curl "https://generativelanguage.googleapis.com/v1beta/models?key=YOUR_GEMINI_API_KEY"
```

### Ollama (Local Models)
Install Ollama:
```bash
# Linux/macOS
curl -fsSL https://ollama.ai/install.sh | sh

# Pull a model
ollama pull deepseek-coder:6.7b
```

Configuration:
```yaml
llm:
  provider: ollama
  providers:
    ollama:
      base-url: http://localhost:11434
      model: deepseek-coder:6.7b
      temperature: 0.1
      max-tokens: 2048
```

## Test Cases

The application includes comprehensive test cases in YAML format. Test cases are organized into two directories:

- **`src/main/resources/passed-test-cases/`** - 7 test cases that consistently pass
- **`src/main/resources/test-cases/`** - 5 test cases for validation

### Test Case Format
```yaml
prompt: "Create a Spring service with methods to reverse a string, check if it's a palindrome, and count vowels"
fullClassName: "com.example.llmdyn.StringUtilsService"
tests:
  - methodName: "reverse"
    args: ["hello"]
    expectedResult: "olleh"
  - methodName: "isPalindrome"
    args: ["racecar"]
    expectedResult: true
  - methodName: "countVowels"
    args: ["hello world"]
    expectedResult: 3
```

### Available Test Cases

#### Passed Test Cases (7)
1. **string-utils.yaml** - String manipulation (reverse, palindrome, count vowels)
2. **array-utils.yaml** - Array operations (findMax, findMin, average, remove duplicates)
3. **email-validator.yaml** - Email format validation using regex
4. **product-crud.yaml** - JPA Product entity with CRUD operations
5. **math-utils.yaml** - Mathematical utilities (factorial, fibonacci, isPrime, gcd)
6. **phone-validator.yaml** - US phone number validation (multiple formats)
7. **book-crud.yaml** - JPA Book entity with complete CRUD operations

#### Test Cases (5)
1. **calculator.yaml** - Basic arithmetic operations (add, subtract, multiply, divide, factorial)
2. **json-parser.yaml** - JSON parsing utilities (parse, convert, extract values)
3. **password-validator.yaml** - Password strength validation
4. **date-utils.yaml** - Date utilities (leap year, days between dates)
5. **app-user-crud.yaml** - JPA AppUser entity with CRUD operations

### Configuring Test Cases Directory
Set the test cases directory in `application.yml`:
```yaml
testcases:
  dir: src/main/resources/passed-test-cases  # or test-cases
```

## API Endpoints

### Run All Test Cases
Execute all test case files from the configured test cases directory.

**Endpoint:** `GET /api/test-runner/run-all`

**Query Parameters (optional):**
- `promptProfile`: `ENHANCED` (default) or `SIMPLE`
- `includeProjectContext`: `true` (default) or `false`

**Example:**
```bash
curl -s http://localhost:8080/api/test-runner/run-all | jq
curl -s "http://localhost:8080/api/test-runner/run-all?promptProfile=ENHANCED&includeProjectContext=true" | jq
curl -s "http://localhost:8080/api/test-runner/run-all?promptProfile=SIMPLE&includeProjectContext=false" | jq
```

**Response:**
```json
{
  "generationOptions": {
    "promptProfile": "ENHANCED",
    "includeProjectContext": true
  },
  "totalTests": 37,
  "totalPassed": 32,
  "totalFailed": 5,
  "firstFailureDenominator": 19,
  "firstFailureDistribution": [
    {
      "level": "LEVEL_3_SPRING_CONTEXT_INIT",
      "category": "Spring Context Init.",
      "frequency": 8,
      "percentage": 42.11
    }
  ],
  "table2": {
    "title": "TABLE 2. DISTRIBUTION OF FIRST FAILURES IN GENERATED SPRING BOOT APPLICATIONS",
    "sampleSize": 19,
    "rows": [
      { "errorCategory": "Generation/Extraction", "frequency": 1, "percentage": 5.26 },
      { "errorCategory": "Compilation", "frequency": 3, "percentage": 15.79 },
      { "errorCategory": "Spring Context Init.", "frequency": 8, "percentage": 42.11 },
      { "errorCategory": "Persistence/Database", "frequency": 4, "percentage": 21.05 },
      { "errorCategory": "Functional (L5/L6 merged)", "frequency": 3, "percentage": 15.79 }
    ],
    "unclassifiedFrequency": 0
  },
  "results": [
    {
      "fileName": "string-utils.yaml",
      "passed": 5,
      "failed": 0,
      "scenarioResults": [...]
    },
    {
      "fileName": "book-crud.yaml",
      "passed": 4,
      "failed": 1,
      "scenarioResults": [...]
    }
  ]
}
```

## How It Works

### Architecture Overview
1. **Test Definition** - Define test cases in YAML format with prompts and expected results
2. **Code Generation** - LLM generates Java code based on natural language prompts with project context
3. **Runtime Compilation** - Generated code is compiled using Java Compiler API
4. **Dynamic Loading** - Compiled classes are loaded into the Spring context at runtime
5. **Test Execution** - Tests are executed and results are validated against expected outputs
6. **Reporting** - Detailed test results with pass/fail status and error details

### Key Components

#### Service Layer
- **`TestRunner`** - Orchestrates batch test execution and generates reports
- **`TestCaseExecutorService`** - Executes individual test cases from YAML files
- **`DynamicTestExecutionService`** - Invokes methods on dynamically loaded classes
- **`CodeGenerationService`** - Generates Java code using LLM with context enrichment
- **`ProjectContextService`** - Provides project structure context to improve code generation
- **`DatabaseCleanupService`** - Manages database state between test runs

#### Runtime Layer
- **`DynamicCodeExecutor`** - Compiles Java source code at runtime and loads classes
- **`BeanRegistrar`** - Registers dynamically generated classes as Spring beans
- **`DynamicEntityManagerFactory`** - Manages JPA entities created at runtime

#### Controller Layer
- **`TestRunnerController`** - REST API for triggering test execution

#### LLM Integration
- **`LLMServiceFactory`** - Factory for creating LLM service instances
- **`ChatGPTService`** - OpenAI GPT integration
- **`GeminiService`** - Google Gemini integration
- **`OllamaService`** - Local Ollama model integration

### Workflow
1. **Test Discovery** - Scans configured directory for YAML test case files
2. **Database Preparation** - Truncates relevant tables to ensure clean state
3. **Code Generation** - For each test case:
   - Sends prompt with project context to configured LLM
   - Extracts generated Java code (handles various LLM response formats)
   - Removes unwanted separators or markdown artifacts
4. **Compilation** - Compiles generated code using Java Compiler API
5. **Bean Registration** - Registers compiled classes as Spring beans
6. **Test Execution** - Executes each test scenario:
   - Invokes methods with provided arguments
   - Compares actual results with expected results
   - Captures exceptions and error details
7. **Reporting** - Generates detailed reports with:
   - Pass/fail counts per test file
   - Individual test scenario results
   - Exception stack traces for failures
   - Overall success rate

## Configuration

### Application Properties
| Property | Description | Default |
|----------|-------------|---------|
| `llm.provider` | Active LLM provider (chatgpt, gemini, ollama) | chatgpt |
| `llm.api.key` | API key for the provider | - |
| `llm.providers.openai.model` | OpenAI model name | gpt-4 |
| `llm.providers.gemini.model` | Gemini model name | gemini-2.5-flash |
| `llm.providers.ollama.model` | Ollama model name | deepseek-coder:6.7b |
| `dynamic.compile.output` | Directory for compiled classes | ./generated-classes |
| `testcases.dir` | Test cases directory | src/main/resources/test-cases |
| `server.port` | Server port | 8080 |

### Failure Taxonomy (First Failure)
`run-all` classifies the first failure per test file into these categories:
1. `Generation/Extraction`
2. `Compilation`
3. `Spring Context Init.`
4. `Persistence/Database`
5. `Functional (L5/L6 merged)`

The response contains `firstFailureDistribution` (level-wise), `firstFailureErrorCodeDistribution` (fine-grained code-wise), and `table2`, and the same Table 2 is printed to console.

Each `firstFailure` now also carries a granular `errorCode` (for example `GEN_LLM_API_ERROR`, `CMP_CANNOT_FIND_SYMBOL`, `CTX_BEAN_CREATION`, `DB_CONSTRAINT_VIOLATION`, `EXEC_NO_SUCH_METHOD`) plus root-cause metadata (`rootCauseType`, `rootCauseMessage`) for fine-grained analysis.

`table2` remains derived from `FailureLevel`, so historical category-level reporting stays comparable.

### Logging
Enable debug logging for troubleshooting:
```yaml
logging:
  level:
    com.example.llmdyn: DEBUG
```

## Troubleshooting

### Common Issues

#### 1. Compilation Errors
**Problem:** Generated code fails to compile with syntax errors or separator lines

**Solution:**
- The system automatically removes LLM-injected separators like `--- Repository: ... ---`
- Check `./generated-classes` directory for the generated source code
- Verify the LLM is generating clean Java code without markdown formatting

#### 2. LLM API Errors
**Problem:** `NullPointerException` or API error responses

**Solutions:**
- **OpenAI:** Verify API key and model availability (gpt-4 requires specific access)
- **Gemini:** Check API key and verify model access:
  ```bash
  curl "https://generativelanguage.googleapis.com/v1beta/models?key=YOUR_KEY"
  ```
- **Ollama:** Ensure Ollama is running and model is pulled:
  ```bash
  ollama list
  ollama pull deepseek-coder:6.7b
  ```

#### 3. Database Errors
**Problem:** Entity creation fails or constraint violations

**Solutions:**
- Ensure PostgreSQL is running and accessible
- Verify database credentials in `application.yml`
- Check that `spring.jpa.hibernate.ddl-auto` is set to `update`
- Review generated entity annotations (@Entity, @Table, @Id)

#### 4. Method Not Found
**Problem:** `NoSuchMethodException: No compatible method found`

**Solution:**
- Check test case arguments match the generated method signature
- For entity updates, ensure the method accepts the correct number of parameters
- Review the generated service class in `./generated-classes`

#### 5. Test Comparison Failures
**Problem:** Tests fail with "Comparison failed"

**Solution:**
- Check expected result format matches actual return type
- For entities, ensure all required fields are included
- For collections, verify order and content match expectations

### Dependency Issues
- Ensure `spring-boot-starter-parent` version is 3.2.0
- Java compiler source/target must be set to 17
- PostgreSQL driver version should be compatible (42.7.5+)

### Performance Tips
- Use `passed-test-cases` directory for stable tests
- Set lower `temperature` values (0.1) for more consistent code generation
- Use Ollama for faster local development without API costs

## Security

**Important Security Considerations:**

1. **API Key Management**
   - Never commit API keys to version control
   - Use environment variables for sensitive credentials
   - Rotate API keys regularly

2. **Generated Code Trust**
   - LLM-generated code is untrusted by default
   - Review generated code before production use
   - Consider sandboxing for production environments
   - Validate all inputs to dynamically generated methods

3. **Database Access**
   - Use restricted database users with minimal privileges
   - Implement proper input validation in generated entities
   - Monitor for SQL injection in dynamic queries

4. **Network Security**
   - Restrict API endpoints in production
   - Use HTTPS for all external communications
   - Implement rate limiting for test execution endpoints

## Future Enhancements

Potential improvements for the project:

1. **Multi-Model Ensemble** - Use multiple LLMs and vote on best generated code
2. **Code Quality Metrics** - Integrate static analysis tools (SonarQube, Checkstyle)
3. **Version Control** - Track generated code versions and rollback capabilities
4. **UI Dashboard** - Web interface for test execution and results visualization
5. **CI/CD Integration** - GitHub Actions workflow for automated test execution
6. **Custom Templates** - User-defined code templates for specific patterns
7. **Performance Benchmarking** - Track code generation and execution performance
8. **Multi-Database Support** - MySQL, MongoDB, and other database integrations

## Contributing

Contributions are welcome! Please follow these guidelines:

1. Fork the repository
2. Create a feature branch (`git checkout -b feature/amazing-feature`)
3. Commit your changes (`git commit -m 'Add amazing feature'`)
4. Push to the branch (`git push origin feature/amazing-feature`)
5. Open a Pull Request

### Development Setup

```bash
# Clone the repository
git clone https://github.com/yourusername/spring-boot-dynamic-llm-starter.git
cd spring-boot-dynamic-llm-starter

# Install dependencies
mvn clean install

# Run tests
mvn test

# Run the application
mvn spring-boot:run
```

## License
See the repository for license details.

