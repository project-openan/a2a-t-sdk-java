# 1 a2a-t-sdk-java Developer Guide

| Category | Description |
| -------- | ----------- |
| Target readers | Developers, integration and deployment engineers, and project delivery O&M personnel who build multi-agent protocol interactions on the A2A-T SDK |
| Document purpose | This document describes the complete installation, parameter configuration, and minimal practice of the A2A-T SDK. It helps users complete SDK integration, feature development, and production rollout quickly and to standard. |
| Prerequisites | Understand the data model definitions and usage of the A2A multi-agent protocol, understand the AgentCard model definition and usage, and understand registry center related functions |

## 1.1 Feature Introduction

### 1.1.1 A2A-T Capabilities
A2A-T (Agent-to-Agent Telecom) is a telecom-domain multi-agent interconnection protocol built on the A2A protocol, designed for complex collaboration scenarios in the telecom domain.

Business scenarios in the telecom domain are complex and demanding; the interconnection and collaboration of O&M agents require dedicated protocol support. Building on the A2A protocol, the A2A-T solution applies extensions focused on the information models, task negotiation, and collaboration security related to telecom-domain service flows.

a2a-t-sdk-java is a Java SDK for telecom agent collaboration scenarios. It generates, validates, and negotiates task prompts in A2A-T interactions. The SDK is suitable for integration by client agents, server agents, and upper-layer orchestration systems.

Main capabilities include:

- **Client-side template message generation**: the client generates protocol messages conforming to the A2A-T format from natural-language or structured input.
- **Server-side template message validation**: the server validates whether A2A-T protocol-format messages sent by the client match the scenario, template, and slot constraints.
- **Negotiation content API**: supports the `information`, `feasibility`, and `target` negotiation types plus `abort` termination messages, with template-driven negotiation message generation and validation; negotiation session state travels in the message metadata (`negotiationContext`) and the SDK itself is stateless.
- **Template resource management**: bundles scenario, slot, template, and system prompt resources, and supports two resource loading modes: `classpath` built-in resources and `local_file` local file resources.
- **LLM adaptation**: connects to external large models through OpenAI-compatible call chains.
- **Observability**: automatically records traces, metrics, and structured logs of SDK client/server calls based on OpenTelemetry; integrate by passing one constructor argument on each of the client and the server, with no business code changes, and it can be switched off entirely as needed (see 1.7).

For the API list and usage details provided by the SDK, see [API_Reference.md](API_Reference.md).

### 1.1.2 Relationship Between the A2A-T SDK and the A2A SDK

The A2A-T protocol is an extension of the A2A protocol. The A2A-T SDK is provided for the extended protocol content, supporting rapid construction of agents for complex collaboration scenarios in the telecom domain.

The A2A-T SDK is independent of the A2A SDK. By integrating both the A2A-T SDK and the A2A SDK, you can build agents that support the A2A-T protocol and achieve deterministic, highly reliable, efficient, and secure collaboration among multiple agents in the telecom domain. The A2A SDK to pair with in the Java ecosystem is a2a-java (`org.a2aproject.sdk`).

```mermaid
flowchart LR
    subgraph Server["Server Agent"]
        B0["Server agent business code"]
        B1["A2A Server SDK<br><br>1. Receive requests<br>2. Task management and event queue management<br>..."]
        B2["A2A-T Server SDK<br><br>1. Template compliance validation and parameter extraction<br>2. Negotiation message validation<br>..."]
        B0 --receive responses--- B1
        B0 --A2A-T message validation and parameter extraction--- B2
    end

    subgraph Client["Client Agent"]
        A0["Client agent business code"]
        A1["A2A-T Client SDK<br><br>1. Provide A2A-T prompt templates<br>2. Generate A2A-T protocol template messages<br>3. Negotiation message generation<br>..."]
        A2["A2A Client SDK<br><br>1. Provide the A2A standard data object model<br>2. Task management and event queue management<br>3. Send requests, multi-protocol support: JSON-RPC, HTTP/REST<br>..."]
        A0 --generate A2A-T protocol messages--- A1
        A0 --assemble A2A extensions and send requests--- A2
    end

    Client -- HTTPS A2A-T requests --> Server
    Server -- HTTPS A2A-T responses --> Client

```

### 1.1.3 Typical Interaction Scenarios of the A2A-T SDK

A typical multi-agent collaboration interaction scenario involves at least three components: the client agent, the server agent, and the registry center.

The relationships between the components are shown below:

```mermaid
flowchart TD
    subgraph Client["Client Agent"]
        A1["A2A-T Client SDK<br><br>Prompt template generation: generate*PromptFromText"]
        A2["A2A Client SDK<br><br>Sends requests over HTTP/REST"]
        A1 --> A2
    end

    subgraph Server["Server Agent"]
        B1["A2A-T Server SDK<br><br>Compliance validation and parameter extraction: validate*AndDataFilling"]
        B2["A2A Server SDK<br><br>Receives requests"]
        B2 --> B1
    end

    Registry["Registry Center (registry-center)"]

    A2 -- HTTPS --> B2
    Client -. Register / Discover .-> Registry
    Server -. Register / Discover .-> Registry
```



## 1.2 Constraints and Limitations

1. JDK 17+ is required, and the build tool must be Maven 3.8+.
2. Prompt generation/validation only needs `a2a-t-client` or `a2a-t-server`; the official A2A SDK is not required. For full multi-agent protocol interaction, depend on the `a2a-t-client-with-a2a` / `a2a-t-server-with-a2a` aggregator instead, which pulls in the official A2A Java SDK (a2a-java, `org.a2aproject.sdk`) transitively — no separate declaration needed. A2A-T SDK `1.2.3` is verified against a2a-java `1.5.1.Final`; if you pin your own version, keep every `org.a2aproject.sdk` module on the same version (see [1.4.5 Dependency Versions and Conflict Troubleshooting](#145-dependency-versions-and-conflict-troubleshooting)).
3. Prompt resources support two sources: `classpath` (default; loads the resources bundled in the `a2a-t-resources` jar) and `local_file` (local file resources); in `local_file` mode business content is local-first and falls back to the built-in copy when missing (overlay).
4. The SDK is stateless: negotiation session state travels with the A2A-T metadata (`negotiationContext`) of each message and is not stored inside the SDK; the legacy state-machine negotiation APIs (`startNegotiation` / `receiveNegotiation` / `continueNegotiation` and the `negotiation/{handler,runtime,store,types}` packages) were deprecated since v1.1.0 and removed in v1.2.2.
5. The A2A-T SDK does not provide an agent HTTP service framework, a registry center client, authentication, or key management capabilities; these must be integrated by the business system.

## 1.3 Environment Preparation

### 1.3.1 Environment Requirements

| Item | Requirement |
| ---- | ----------- |
| Java | JDK 17+ |
| Build tool | Maven 3.8+ |
| LLM | An accessible OpenAI service and API key |
| Operating system | Linux, Windows, and macOS all work for development and joint debugging |

### 1.3.2 Setting Up the Environment

Taking a Windows 11 64-bit amd64 development environment as an example

**Install JDK 17**

1. Official download link: https://www.oracle.com/java/technologies/downloads/#java17 (Adoptium Temurin and other distributions also work: https://adoptium.net/temurin/releases/?version=17)

2. Download the Windows x64 Installer (`.msi` or `.exe`) and run it as administrator

3. During installation, select the option — or configure manually afterwards — to set the environment variables: `JAVA_HOME` points to the JDK installation directory, and `%JAVA_HOME%\bin` is added to `PATH`

4. After installation, open a terminal and run the verification command:

   ```shell
   java -version
   # Expected output: openjdk version "17.0.x" ...
   ```

**Install Maven**

1. Official download link: https://maven.apache.org/download.cgi. Download `apache-maven-3.9.x-bin.zip` and extract it to a local directory

2. Configure the environment variables: `MAVEN_HOME` points to the extracted directory, and `%MAVEN_HOME%\bin` is added to `PATH`

3. After installation, run the verification command:

   ```shell
   mvn -version
   # Expected output: Apache Maven 3.9.x
   ```

## 1.4 Basic Development Sample

Purpose: through sample code for the A2A-T client and server, this section helps users get familiar with the SDK integration process quickly and to standard, accelerating feature development and production rollout.

### 1.4.1 Sample API Description

This basic development sample mainly uses the following two A2A-T SDK APIs. In actual development, choose the appropriate APIs according to your business requirements:

**1. A2A-T Client SDK**

API definition and function description: generates a notification subscription prompt message from natural-language text with the specified Notification-T template (skipping scenario recognition). It runs one LLM slot-extraction step and then renders the template deterministically; the generation phase performs built-in slot schema validation.

```java
public MetadataContent generateNotificationPromptFromText(String text, String templateUri)
```

Sample invocation:

```java
import java.nio.file.Path;
import net.openan.a2at.sdk.client.A2ATClient;
import net.openan.a2at.sdk.core.model.MetadataContent;

A2ATClient client = new A2ATClient(Path.of("client.env"));

MetadataContent result = client.generateNotificationPromptFromText(
        "I would like to subscribe to service recovery events. The notification data format is as follows: "
                + "1. Service recovery plan execution status, possible values: not started, finished; "
                + "2. Complaint diagnosis task serial number; 3. OSS-side event serial number; 4. Access port name; "
                + "5. Whether OMC automatic recovery is authorized, possible values: yes, no; 6. Service recovery plan name; 7. Service recovery plan details",
        "Notification-T/network-layer/service-recovery/v1");

/* Output of the generated notification subscription prompt message (result.promptText(); the actual text varies with the LLM slot-extraction result; this example provides no subscribe condition, so the corresponding section is left empty)
## Subscription Description
Please complete the network-side service recovery event subscription and reporting task based on the following <Notification Topic>, <Subscribe Condition>, <Notification Data Format>, and <Expected Output> information.

## Notification Topic
Service recovery event

## Subscribe Condition

## Notification Data Format
1. Service recovery plan execution status, possible values: not started, finished
2. Complaint diagnosis task serial number
3. OSS-side event serial number
4. Access port name
5. Whether OMC automatic recovery is authorized, possible values: yes, no
6. Service recovery plan name
7. Service recovery plan details

## Expected Output
1. Subscription result, possible values: success
2. After a successful subscription, report messages per the <Notification Data Format>
*/
```

**2. A2A-T Server SDK**

API definition and function description: validates whether a Notification-T notification subscription prompt message matches the template and slot constraints, and extracts parameters (subscription topic, subscription condition, notification data format, etc.) per the caller's schema.

```java
public FilledParamData validateNotificationPromptAndDataFilling(
        String prompt, Map<String, Object> schema, String templateUri)
```

Sample invocation: validates the notification subscription message sent by the client and extracts the subscription parameters

```java
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import net.openan.a2at.sdk.core.model.FilledParamData;
import net.openan.a2at.sdk.server.A2ATServer;

A2ATServer server = new A2ATServer(Path.of("server.env"));

Map<String, Object> validationSchema = Map.of(
        "type", "object",
        "properties", Map.of(
                "topic", Map.of("type", "string", "description", "Subscription topic (required). The name of the event topic to subscribe to."),
                "subscriptionCondition", Map.of(
                        "type", "string", "description", "Subscription condition (optional). The description of the condition to subscribe to."),
                "notificationDataFormat", Map.of(
                        "type", "string", "description", "Notification data format (required). The description of the notification data format to report.")),
        "required", List.of("topic", "notificationDataFormat"));

// promptText is the text of the notification subscription prompt message generated by the client (see the client sample invocation above)
FilledParamData result = server.validateNotificationPromptAndDataFilling(
        promptText, validationSchema, "Notification-T/network-layer/service-recovery/v1");

/* Subscription parameters extracted per the schema (result.data(); an empty subscription condition
   means the input in this example carries no subscription condition)
{
  topic=Service recovery event,
  subscriptionCondition=,
  notificationDataFormat=Service recovery event data includes: service recovery plan execution status (not started, finished), complaint diagnosis task serial number, OSS-side event serial number, access port name, whether OMC automatic recovery is authorized (yes, no), service recovery plan name, service recovery plan details.
}
*/
```

### 1.4.2 Development Workflow

- Client development workflow

```mermaid
flowchart TD
        Step1["Step1 Install dependencies"] -->
        Step2["Step2 Configure the LLM"]

    Step2 -- Optional for secondary development --> Step3

        Step3["Step3 Initialize the AgentCard"] -->
        Step4["Step4 Register and discover the AgentCard"]

    Step2 --> Step5

        Step5["Step5 Initialize the A2A-T client"] -->
        Step6["Step6 Generate the A2A-T template message"] -->
        Step7["Step7 Activate the A2A-T extension in request headers"] -->
        Step8["Step8 Send the request with the A2A-T extension"]
```

> Secondary development means an agent has already been developed based on A2A and integrated with a registry center.

- Server development workflow:

```mermaid
flowchart TD
        Step1["Step1 Install dependencies"] -->
        Step2["Step2 Configure the LLM"]

    Step2 -- Optional for secondary development --> Step3

        Step3["Step3 Initialize the AgentCard"] -->
        Step4["Step4 Register and discover the AgentCard"]

    Step2 --> Step5

        Step5["Step5 Initialize the A2A-T server"] -->
        Step6["Step6 Receive and validate the message on the server"] -->
        Step7["Step7 Execute internal business logic on the server"] -->
        Step8["Step8 Fill in the A2A response headers and return the response"]
```




### 1.4.3 Sample Client Development Steps

#### Step1 Install Dependencies

Business projects can use the BOM to manage A2A-T SDK versions uniformly:

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>net.openan.a2a-t.sdk</groupId>
            <artifactId>a2a-t-bom</artifactId>
            <version>1.2.3</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

Client agent dependencies:

```xml
<!-- A2A-T client + official A2A Java SDK in a single aggregator dependency -->
<dependency>
    <groupId>net.openan.a2a-t.sdk</groupId>
    <artifactId>a2a-t-client-with-a2a</artifactId>
</dependency>
```

> - For prompt-only usage without A2A protocol interaction, use `a2a-t-client` instead; it does not pull in a2a-java.
> - The a2a-java version is managed by the aggregator (`1.5.1.Final` for A2A-T `1.2.3`); do not declare versions for individual `org.a2aproject.sdk` modules unless you intentionally override them.
>
> In the samples of this guide, A2A requests are uniformly sent through the A2A official Java SDK (the `Client` + REST transport of a2a-java).
>
> Only AgentCard registration and discovery with the registry center uses the JDK built-in `HttpClient` and Jackson (the registry center is outside the scope of a2a-java capabilities; business systems may replace them with any HTTP client and JSON library such as OkHttp or Spring RestTemplate). To use Jackson on the client, add:
>
> ```xml
> <dependency>
>  <groupId>com.fasterxml.jackson.core</groupId>
>  <artifactId>jackson-databind</artifactId>
>  <version>2.20.1</version>
> </dependency>
> ```

#### Step2 Configure the LLM

Copy the content of the `env.example` file in the repository root into `client.env` (`server.env` on the server side) and configure it as follows:

```properties
# Controls the language used by prompt runtime components.
A2AT_LANGUAGE=en-US

# Selects the prompt source backend (classpath | local_file).
A2AT_PROMPT_SOURCE_TYPE=classpath

# Required when A2AT_PROMPT_SOURCE_TYPE=local_file
A2AT_PROMPT_RESOURCE_LOCAL_ROOT_DIR=

# Selects the LLM provider used by the shared client.
A2AT_LLM_PROVIDER=openai

# Selects the default model name for the configured provider.
A2AT_LLM_MODEL=deepseek-chat

# API key for the configured LLM provider.
A2AT_LLM_API_KEY={your_llm_api_key}

# Base URL for the configured LLM provider.
A2AT_LLM_BASE_URL=https://api.deepseek.com

# Input limits
A2AT_INPUT_TEXT_MAX_CHARS=16384
```

The SDK also supports file-less configuration through same-named OS environment variables. For example, set `A2AT_LLM_PROVIDER`, `A2AT_LLM_MODEL`, `A2AT_LLM_BASE_URL`, and `A2AT_LLM_API_KEY` in the process environment, then construct `new A2ATClient()` or `new A2ATServer()`. The no-arg constructors attempt to load `./.env` first but allow it to be absent.

Configuration rules:

1. Precedence is **keys defined in the `.env` file > same-named OS environment variables > SDK defaults**.
2. A file entry such as `KEY=` is an explicit empty value and does not fall back to the environment. Depending on the key, it selects an SDK default or fails required-key validation.
3. File values support `${VAR}` references to process environment variables or earlier file entries; undefined references expand to an empty value. For example, `A2AT_LLM_API_KEY=${LLM_API_KEY}` avoids storing the key directly in the file.
4. An explicitly supplied path must exist, while the default `./.env` used by a no-arg constructor may be absent. Configuration is captured at construction; reconstruct the facade after changing environment variables.

> `A2AT_LLM_API_KEY` is the key used to **call the external large model**. Keep it safe.
>
> The SDK connects to external large models through OpenAI-compatible interfaces. `A2AT_LLM_PROVIDER` currently supports only `openai`; when connecting to OpenAI-compatible services such as DeepSeek, specify the service address with `A2AT_LLM_BASE_URL` and the model name with `A2AT_LLM_MODEL`.

#### Step3 Initialize the AgentCard

a2a-java officially recommends building the `AgentCard` (`org.a2aproject.sdk.spec.AgentCard`) with its Builder; you can declare the supported A2A-T templates in `capabilities.extensions`. When registering with the registry center, the AgentCard is serialized into JSON (wrapped as `{"agentCards": [...]}`).

- Reference client AgentCard definition (you can declare the supported A2A-T templates in `extensions`):

```java
import java.util.List;
import org.a2aproject.sdk.spec.AgentCapabilities;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.AgentExtension;
import org.a2aproject.sdk.spec.AgentInterface;
import org.a2aproject.sdk.spec.AgentProvider;
import org.a2aproject.sdk.spec.AgentSkill;

private static final String TASK_T_EXT_URI =
        "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Task-T/v1";
private static final String NOTIFICATION_T_EXT_URI =
        "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Notification-T/v1";

private static AgentCard buildClientAgentCard() {
    return AgentCard.builder()
            .name("Transmission workbench agent")
            .description("Transport network O&M management agent providing O&M capabilities such as circuit recovery verification, base station outage root cause analysis, and network element hidden danger inspection")
            .provider(new AgentProvider("ZzNode", "https://example.com"))
            .version("1.0.0")
            .capabilities(AgentCapabilities.builder()
                    .streaming(true)
                    .pushNotifications(false)
                    .extendedAgentCard(false)
                    .extensions(List.of(
                            AgentExtension.builder()
                                    .uri(TASK_T_EXT_URI)
                                    .description("Extension of structured prompt Task-T requests.")
                                    .build(),
                            AgentExtension.builder()
                                    .uri(NOTIFICATION_T_EXT_URI)
                                    .description("Extension of structured prompt Notification-T requests.")
                                    .build()))
                    .build())
            .defaultInputModes(List.of("application/json", "text/plain"))
            .defaultOutputModes(List.of("application/json", "text/plain"))
            .skills(List.of(
                    AgentSkill.builder()
                            .id("circuit-recovery-verification")
                            .name("Circuit recovery verification agent")
                            .description("Circuit service recovery verification skill. Substitutes the circuit name in the request into a fixed JSON template and returns the service recovery verification result. Used when the user mentions \"service recovery verification\", \"circuit recovery verification\", \"circuit recovery verification\", or similar requests. Applicable to scenarios that need to confirm the service recovery status of a specified circuit.")
                            .tags(List.of("circuit recovery verification", "service recovery verification", "circuit-recovery"))
                            .examples(List.of(
                                    "Verify service recovery for circuits: LYSPELC3, SN3 Phase 2 - LYXLSJLT1 Building 10GE1049641NR",
                                    "Verify service recovery for circuit XXX",
                                    "circuit recovery verification for circuit XXX"))
                            .inputModes(List.of("application/json", "text/plain"))
                            .outputModes(List.of("application/json", "text/plain"))
                            .build(),
                    AgentSkill.builder()
                            .id("ne-hidden-danger")
                            .name("NE hidden danger inspection agent")
                            .description("Network element hidden danger inspection skill. Inspects whether the specified network element still has new hidden dangers based on the input network element name. Used when the user mentions \"hidden danger inspection\", \"check hidden dangers\", \"NE inspection\", \"ne hidden danger\", or similar requests. Applicable to scenarios that need to check the hidden danger status of a specified network element.")
                            .tags(List.of("NE inspection", "hidden danger inspection", "NE-inspection"))
                            .examples(List.of(
                                    "Check whether NE QZHA-HAZBYSDGG-HRHH still produces new hidden dangers",
                                    "Check whether NE XXX still has hidden dangers",
                                    "Check if NE XXX has any hidden dangers"))
                            .inputModes(List.of("application/json", "text/plain"))
                            .outputModes(List.of("application/json", "text/plain"))
                            .build()))
            .supportedInterfaces(List.of(
                    new AgentInterface("HTTP+JSON", "http://10.xx.xx.xx:26335/a2a/v1", "", "1.0")))
            .build();
}
```

- Reference client AgentCard JSON message:

```json
{
  "agentCards": [
    {
      "name": "Transmission workbench agent",
      "description": "Transport network O&M management agent providing O&M capabilities such as circuit recovery verification, base station outage root cause analysis, and network element hidden danger inspection",
      "supportedInterfaces": [
        {
          "url": "http://10.xx.xx.xx:26335/a2a/v1",
          "protocolBinding": "HTTP+JSON",
          "protocolVersion": "1.0"
        }
      ],
      "provider": {
        "organization": "ZzNode"
      },
      "version": "1.0.0",
      "capabilities": {
        "streaming": true,
        "pushNotifications": false,
        "extensions": [
          {
            "uri": "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Task-T/v1",
            "description": "Extension of structured prompt Task-T requests."
          },
          {
            "uri": "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Notification-T/v1",
            "description": "Extension of structured prompt Notification-T requests."
          }
        ],
        "extendedAgentCard": false
      },
      "securitySchemes": {
        "bearerAuth": {
          "httpAuthSecurityScheme": {
            "description": "Query the accessSession through the login API with the username and password, and then use the accessSession for bearer authentication.",
            "scheme": "Bearer"
          }
        }
      },
      "defaultInputModes": [
        "application/json",
        "text/plain"
      ],
      "defaultOutputModes": [
        "application/json",
        "text/plain"
      ],
      "skills": [
        {
          "id": "circuit-recovery-verification",
          "name": "Circuit recovery verification agent",
          "description": "Circuit service recovery verification skill. Substitutes the circuit name in the request into a fixed JSON template and returns the service recovery verification result. Used when the user mentions \"service recovery verification\", \"circuit recovery verification\", \"circuit recovery verification\", or similar requests. Applicable to scenarios that need to confirm the service recovery status of a specified circuit.",
          "tags": [
            "circuit recovery verification",
            "service recovery verification",
            "circuit-recovery"
          ],
          "examples": [
            "Verify service recovery for circuits: LYSPELC3, SN3 Phase 2 - LYXLSJLT1 Building 10GE1049641NR",
            "Verify service recovery for circuit XXX",
            "circuit recovery verification for circuit XXX"
          ],
          "inputModes": [
            "application/json",
            "text/plain"
          ],
          "outputModes": [
            "application/json",
            "text/plain"
          ]
        },
        {
          "id": "ne-hidden-danger",
          "name": "NE hidden danger inspection agent",
          "description": "Network element hidden danger inspection skill. Inspects whether the specified network element still has new hidden dangers based on the input network element name. Used when the user mentions \"hidden danger inspection\", \"check hidden dangers\", \"NE inspection\", \"ne hidden danger\", or similar requests. Applicable to scenarios that need to check the hidden danger status of a specified network element.",
          "tags": [
            "NE inspection",
            "hidden danger inspection",
            "NE-inspection"
          ],
          "examples": [
            "Check whether NE QZHA-HAZBYSDGG-HRHH still produces new hidden dangers",
            "Check whether NE XXX still has hidden dangers",
            "Check if NE XXX has any hidden dangers"
          ],
          "inputModes": [
            "application/json",
            "text/plain"
          ],
          "outputModes": [
            "application/json",
            "text/plain"
          ]
        }
      ]
    }
  ]
}
```

#### Step4 Register and Discover the AgentCard

- **AgentCard registration**: publish the client AgentCard to the registry center. The address and URI of the registry center depend on the actual deployment

```java
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.a2aproject.sdk.spec.AgentCard;

private static final HttpClient HTTP_CLIENT = HttpClient.newHttpClient();
private static final ObjectMapper MAPPER = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL);

private static void registerAgentCard(String registryBaseUrl, AgentCard agentCard)
        throws Exception {
    String payload = MAPPER.writeValueAsString(Map.of("agentCards", List.of(agentCard)));
    HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(registryBaseUrl + "/rest/v1/registry-center/agent-cards"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload))
            .build();
    HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() != 201) {
        throw new IllegalStateException("AgentCard registration failed: " + response.statusCode());
    }
}
```

- **AgentCard discovery**: query the registry center by the target agent name or skill to obtain its AgentCard, and thereby the `url` and supported skills

```java
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.core.type.TypeReference;

private static Map<String, Object> discoverAgent(
        String registryBaseUrl, String organization, String name) throws Exception {
    HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(registryBaseUrl + "/rest/v1/registry-center/agent-cards/"
                    + organization + "/" + name))
            .GET()
            .build();
    HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() >= 400) {
        throw new IllegalStateException("AgentCard query failed: " + response.statusCode());
    }
    Map<String, Object> payload =
            MAPPER.readValue(response.body(), new TypeReference<Map<String, Object>>() {});
    return (Map<String, Object>) ((List<?>) payload.get("agentCards")).get(0);
}
```

The discovery result is the JSON structure returned by the registry center. Because a2a-java's `Client.builder(...)` takes an `org.a2aproject.sdk.spec.AgentCard` object, convert it into the official AgentCard model:

```java
import java.util.List;
import java.util.Map;
import org.a2aproject.sdk.spec.AgentCapabilities;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.AgentExtension;
import org.a2aproject.sdk.spec.AgentInterface;
import org.a2aproject.sdk.spec.AgentProvider;
import org.a2aproject.sdk.spec.AgentSkill;

@SuppressWarnings("unchecked")
private static AgentCard toAgentCard(Map<String, Object> registryAgentCard) {
    Map<String, Object> provider = (Map<String, Object>) registryAgentCard.getOrDefault("provider", Map.of());
    Map<String, Object> capabilities = (Map<String, Object>) registryAgentCard.getOrDefault("capabilities", Map.of());
    List<Map<String, Object>> extensionMaps =
            (List<Map<String, Object>>) capabilities.getOrDefault("extensions", List.of());
    List<Map<String, Object>> skillMaps =
            (List<Map<String, Object>>) registryAgentCard.getOrDefault("skills", List.of());
    List<Map<String, Object>> interfaceMaps =
            (List<Map<String, Object>>) registryAgentCard.getOrDefault("supportedInterfaces", List.of());

    return AgentCard.builder()
            .name(string(registryAgentCard.get("name")))
            .description(string(registryAgentCard.get("description")))
            .provider(new AgentProvider(string(provider.get("organization")), string(provider.get("url"))))
            .version(string(registryAgentCard.get("version")))
            .capabilities(AgentCapabilities.builder()
                    .streaming(Boolean.TRUE.equals(capabilities.get("streaming")))
                    .pushNotifications(Boolean.TRUE.equals(capabilities.get("pushNotifications")))
                    .extendedAgentCard(Boolean.TRUE.equals(capabilities.get("extendedAgentCard")))
                    .extensions(extensionMaps.stream()
                            .map(extension -> AgentExtension.builder()
                                    .uri(string(extension.get("uri")))
                                    .description(string(extension.get("description")))
                                    .required(Boolean.TRUE.equals(extension.get("required")))
                                    .build())
                            .toList())
                    .build())
            .defaultInputModes(stringList(registryAgentCard.get("defaultInputModes")))
            .defaultOutputModes(stringList(registryAgentCard.get("defaultOutputModes")))
            .skills(skillMaps.stream()
                    .map(skill -> AgentSkill.builder()
                            .id(string(skill.get("id")))
                            .name(string(skill.get("name")))
                            .description(string(skill.get("description")))
                            .tags(stringList(skill.get("tags")))
                            .build())
                    .toList())
            .supportedInterfaces(interfaceMaps.stream()
                    .map(agentInterface -> new AgentInterface(
                            string(agentInterface.get("protocolBinding")),
                            string(agentInterface.get("url")),
                            string(agentInterface.getOrDefault("tenant", "")),
                            string(agentInterface.getOrDefault("protocolVersion", "1.0"))))
                    .toList())
            .build();
}

private static String string(Object value) {
    return value == null ? "" : String.valueOf(value);
}

private static List<String> stringList(Object value) {
    return value instanceof List<?> values ? values.stream().map(String::valueOf).toList() : List.of();
}
```

#### Step5 Initialize the A2A-T Client

```java
import java.nio.file.Path;
import net.openan.a2at.sdk.client.A2ATClient;

A2ATClient client = new A2ATClient(Path.of("client.env"));
```

Both `A2ATClient` and `A2ATServer` accept an explicit `.env` path as shown above. For environment-only or default-file configuration, use `new A2ATClient()` or `new A2ATServer()`: the SDK attempts to read `./.env`, allows it to be absent, and merges same-named OS environment variables using the precedence described in Step2. Explicit relative paths are resolved against the process working directory, so an absolute path is recommended.

#### Step6 Generate the A2A-T Template Message

The client uses the A2A-T Client SDK API `generateNotificationPromptFromText` to generate the Notification-T subscription message (processed_prompt), and then sends it to the target agent as part of an A2A message.

```java
import java.nio.file.Path;
import net.openan.a2at.sdk.client.A2ATClient;
import net.openan.a2at.sdk.core.model.MetadataContent;

A2ATClient client = new A2ATClient(Path.of("client.env"));

// Generate the A2A-T notification subscription prompt message
// (on generation failure a PromptGenerationException is thrown, carrying code and message)
MetadataContent result = client.generateNotificationPromptFromText(
        "I would like to subscribe to service recovery events. The notification data format is as follows: "
                + "1. Service recovery plan execution status, possible values: not started, finished; "
                + "2. Complaint diagnosis task serial number; 3. OSS-side event serial number; 4. Access port name; "
                + "5. Whether OMC automatic recovery is authorized, possible values: yes, no; 6. Service recovery plan name; 7. Service recovery plan details",
        "Notification-T/network-layer/service-recovery/v1");

String processedPrompt = result.promptText();
String extensionUri = result.extensionUri();  // A2A-T extension URI, used for message metadata and request headers
```

#### Step7 Activate the A2A-T Extension in Request Headers

The A2A protocol conveys the protocol version and extension declarations through HTTP headers. The following headers are required:

| Header | Direction | Required | Value |
| ------ | --------- | -------- | ----- |
| `A2A-Version` | Request header | Yes | Protocol version, e.g. `1.0` (the client must carry it with every request) |
| `A2A-Extensions` | Request header | Required when using A2A-T | Comma-separated list of extension URIs, declaring the extensions used by this request |

Sample of filling in client request headers: when sending requests with a2a-java, `A2A-Extensions` is passed in through the headers of `ClientCallContext` (protocol headers such as the protocol version are carried by the a2a-java transport layer as required by the protocol)

```java
import java.util.Map;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallContext;

String notificationPromptExt = "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Notification-T/v1";

ClientCallContext callContext =
        new ClientCallContext(Map.of(), Map.of("A2A-Extensions", notificationPromptExt));
```

#### Step8 Send the Request with the A2A-T Extension

Send the request using the official a2a-java SDK: put the processed prompt into `Message.metadata` (keyed by the extension URI), declare the request headers through `ClientCallContext`, and send it with `Client` over the REST transport.

```java
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import net.openan.a2at.sdk.client.A2ATClient;
import net.openan.a2at.sdk.core.model.MetadataContent;
import org.a2aproject.sdk.client.Client;
import org.a2aproject.sdk.client.ClientEvent;
import org.a2aproject.sdk.client.MessageEvent;
import org.a2aproject.sdk.client.TaskUpdateEvent;
import org.a2aproject.sdk.client.transport.rest.RestTransport;
import org.a2aproject.sdk.client.transport.rest.RestTransportConfig;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallContext;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.MessageSendParams;
import org.a2aproject.sdk.spec.TaskArtifactUpdateEvent;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.a2aproject.sdk.spec.TextPart;

String notificationPromptExt = "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Notification-T/v1";

// 1) Generate the A2A-T template message (see 1.4.3 Step6)
A2ATClient client = new A2ATClient(Path.of("client.env"));
MetadataContent result = client.generateNotificationPromptFromText(
        "I would like to subscribe to service recovery events. The notification data format is as follows: "
                + "1. Service recovery plan execution status, possible values: not started, finished; "
                + "2. Complaint diagnosis task serial number; 3. OSS-side event serial number; 4. Access port name; "
                + "5. Whether OMC automatic recovery is authorized, possible values: yes, no; 6. Service recovery plan name; 7. Service recovery plan details",
        "Notification-T/network-layer/service-recovery/v1");
String processedPrompt = result.promptText();

// 2) Build the A2A message carrying the A2A-T extension (the prompt goes into metadata, keyed by the extension URI)
Message message = Message.builder()
        .messageId(UUID.randomUUID().toString())
        .role(Message.Role.ROLE_USER)
        .parts(new TextPart("I would like to subscribe to service recovery events"))
        .metadata(Map.of(notificationPromptExt, processedPrompt))
        .build();
MessageSendParams params = MessageSendParams.builder().message(message).build();

// 3) Declare the A2A-T extension request header through ClientCallContext (see 1.4.3 Step7)
ClientCallContext callContext =
        new ClientCallContext(Map.of(), Map.of("A2A-Extensions", notificationPromptExt));

// 4) Send the request with the a2a-java Client and consume task events
CountDownLatch done = new CountDownLatch(1);
try (Client a2aClient = Client.builder(agentCard)
        .withTransport(RestTransport.class, new RestTransportConfig())
        .build()) {
    a2aClient.sendMessage(
            params,
            List.of((event, ignored) -> handleEvent(event, done)),
            throwable -> {
                throwable.printStackTrace();
                done.countDown();
            },
            callContext);
    // When the AgentCard declares streaming=true, message:stream streaming is used: sendMessage returns
    // immediately and we wait for the task to reach a terminal state; otherwise message:send blocking mode
    // is used and the task has already finished when sendMessage returns
    done.await();
}

private static void handleEvent(ClientEvent event, CountDownLatch done) {
    if (event instanceof TaskUpdateEvent update) {
        if (update.getUpdateEvent() instanceof TaskStatusUpdateEvent statusUpdate) {
            System.out.println("task-status: " + statusUpdate.status().state());
            if (statusUpdate.status().state().isFinal()) {
                done.countDown();
            }
        } else if (update.getUpdateEvent() instanceof TaskArtifactUpdateEvent artifactUpdate) {
            System.out.println("task-artifact: " + artifactUpdate.artifact().parts());
        }
    } else if (event instanceof MessageEvent messageEvent) {
        System.out.println("task-message: " + messageEvent.getMessage().parts());
    }
}
```

#### Complete Sample Client Code

```java
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import net.openan.a2at.sdk.client.A2ATClient;
import net.openan.a2at.sdk.core.model.MetadataContent;
import org.a2aproject.sdk.client.Client;
import org.a2aproject.sdk.client.ClientEvent;
import org.a2aproject.sdk.client.MessageEvent;
import org.a2aproject.sdk.client.TaskUpdateEvent;
import org.a2aproject.sdk.client.transport.rest.RestTransport;
import org.a2aproject.sdk.client.transport.rest.RestTransportConfig;
import org.a2aproject.sdk.client.transport.spi.interceptors.ClientCallContext;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.MessageSendParams;
import org.a2aproject.sdk.spec.TaskArtifactUpdateEvent;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.a2aproject.sdk.spec.TextPart;

public final class ClientSample {
    private static final String NOTIFICATION_T_EXT_URI =
            "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Notification-T/v1";

    private static final ObjectMapper MAPPER = new ObjectMapper().setSerializationInclusion(JsonInclude.Include.NON_NULL);
    private static final HttpClient HTTP_CLIENT = HttpClient.newHttpClient();

    public static void main(String[] args) throws Exception {
        // 1) Register the client AgentCard and discover the server AgentCard
        registerAgentCard("http://{ip:port}", buildClientAgentCard());  // the client AgentCard defined in 1.4.3 Step3
        AgentCard serverAgentCard = toAgentCard(
                discoverAgent("http://{ip:port}", "Huawei", "RAN Domain Agent"));

        // 2) Use the SDK capability to generate the A2A-T notification subscription prompt message
        A2ATClient client = new A2ATClient(Path.of("client.env"));
        MetadataContent result = client.generateNotificationPromptFromText(
                "I would like to subscribe to service recovery events. The notification data format is as follows: "
                        + "1. Service recovery plan execution status, possible values: not started, finished; "
                        + "2. Complaint diagnosis task serial number; 3. OSS-side event serial number; 4. Access port name; "
                        + "5. Whether OMC automatic recovery is authorized, possible values: yes, no; 6. Service recovery plan name; 7. Service recovery plan details",
                "Notification-T/network-layer/service-recovery/v1");
        String processedPrompt = result.promptText();

        // 3) Build the A2A message carrying the A2A-T extension (request headers declare the extension; the message body carries the A2A-T extension field)
        Message message = Message.builder()
                .messageId(UUID.randomUUID().toString())
                .role(Message.Role.ROLE_USER)
                .parts(new TextPart("I would like to subscribe to service recovery events"))
                .metadata(Map.of(NOTIFICATION_T_EXT_URI, processedPrompt))
                .build();
        MessageSendParams params = MessageSendParams.builder().message(message).build();
        ClientCallContext callContext =
                new ClientCallContext(Map.of(), Map.of("A2A-Extensions", NOTIFICATION_T_EXT_URI));

        // 4) Send the request with the a2a-java Client and consume task events
        CountDownLatch done = new CountDownLatch(1);
        try (Client a2aClient = Client.builder(serverAgentCard)
                .withTransport(RestTransport.class, new RestTransportConfig())
                .build()) {
            a2aClient.sendMessage(
                    params,
                    List.of((event, ignored) -> handleEvent(event, done)),
                    throwable -> {
                        throwable.printStackTrace();
                        done.countDown();
                    },
                    callContext);
            done.await();  // In streaming mode, wait for the task to reach a terminal state
        }
    }

    private static void handleEvent(ClientEvent event, CountDownLatch done) {
        if (event instanceof TaskUpdateEvent update) {
            if (update.getUpdateEvent() instanceof TaskStatusUpdateEvent statusUpdate) {
                System.out.println("task-status: " + statusUpdate.status().state());
                if (statusUpdate.status().state().isFinal()) {
                    done.countDown();
                }
            } else if (update.getUpdateEvent() instanceof TaskArtifactUpdateEvent artifactUpdate) {
                System.out.println("task-artifact: " + artifactUpdate.artifact().parts());
            }
        } else if (event instanceof MessageEvent messageEvent) {
            System.out.println("task-message: " + messageEvent.getMessage().parts());
        }
    }

    private static void registerAgentCard(String registryBaseUrl, AgentCard agentCard)
            throws Exception {
        String payload = MAPPER.writeValueAsString(Map.of("agentCards", List.of(agentCard)));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(registryBaseUrl + "/rest/v1/registry-center/agent-cards"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 201) {
            throw new IllegalStateException("AgentCard registration failed: " + response.statusCode());
        }
    }

    private static Map<String, Object> discoverAgent(
            String registryBaseUrl, String organization, String name) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(registryBaseUrl + "/rest/v1/registry-center/agent-cards/"
                        + organization + "/" + name))
                .GET()
                .build();
        HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 400) {
            throw new IllegalStateException("AgentCard query failed: " + response.statusCode());
        }
        Map<String, Object> payload =
                MAPPER.readValue(response.body(), new TypeReference<Map<String, Object>>() {});
        return (Map<String, Object>) ((List<?>) payload.get("agentCards")).get(0);
    }
}
```

> `buildClientAgentCard()`, `toAgentCard(Map)`, and the `string`/`stringList` helper methods are defined in Step3 and Step4.

### 1.4.4 Sample Server Development Steps

#### Step1-Step5 Prerequisites

Steps such as installing dependencies and configuring the LLM can all reference the [client implementation](#143-sample-client-development-steps). The differences are as follows:

It is recommended that the server agent use the official a2a-java REST reference server (based on Quarkus, which automatically assembles the REST transport, task management, and event queues) to host A2A requests. Add the following dependencies:

```xml
<!-- A2A-T server + official A2A REST reference server (Quarkus based) -->
<dependency>
    <groupId>net.openan.a2a-t.sdk</groupId>
    <artifactId>a2a-t-server-with-a2a</artifactId>
</dependency>

<!-- JSON serialization used for registry center interaction (replaceable with any JSON library) -->
<dependency>
    <groupId>com.fasterxml.jackson.core</groupId>
    <artifactId>jackson-databind</artifactId>
    <version>2.20.1</version>
</dependency>
```

A Quarkus project also needs the Quarkus platform BOM and build plugin (for a complete project scaffold, refer to the official a2a-java [Server Guide](https://a2aproject.github.io/a2a-java/) or generate one at https://code.quarkus.io):

```xml
<properties>
    <quarkus.platform.version>3.30.6</quarkus.platform.version>
</properties>

<dependencyManagement>
    <dependencies>
        <!-- A2A-T SDK BOM (see Step1) -->
        <dependency>
            <groupId>io.quarkus.platform</groupId>
            <artifactId>quarkus-bom</artifactId>
            <version>${quarkus.platform.version}</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<build>
    <plugins>
        <plugin>
            <groupId>io.quarkus.platform</groupId>
            <artifactId>quarkus-maven-plugin</artifactId>
            <version>${quarkus.platform.version}</version>
            <extensions>true</extensions>
            <executions>
                <execution>
                    <goals>
                        <goal>build</goal>
                        <goal>generate-code</goal>
                        <goal>generate-code-tests</goal>
                    </goals>
                </execution>
            </executions>
        </plugin>
    </plugins>
</build>
```

- Initialize the A2A-T server

```java
import java.nio.file.Path;
import net.openan.a2at.sdk.server.A2ATServer;

A2ATServer server = new A2ATServer(Path.of("server.env"));
```

- Initialize the AgentCard: a2a-java officially recommends exposing the AgentCard qualified with `@PublicAgentCard` through a CDI producer (built with the Builder; see 1.4.3 Step3 for the construction approach). Reference server AgentCard definition:

```java
import java.util.List;
import org.a2aproject.sdk.spec.AgentCapabilities;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.AgentExtension;
import org.a2aproject.sdk.spec.AgentInterface;
import org.a2aproject.sdk.spec.AgentProvider;
import org.a2aproject.sdk.spec.AgentSkill;

private static final String TASK_T_EXT_URI =
        "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Task-T/v1";
private static final String NOTIFICATION_T_EXT_URI =
        "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Notification-T/v1";

private static AgentCard buildServerAgentCard() {
    return AgentCard.builder()
            .name("RAN Domain Agent")
            .description("RAN Domain Agent")
            .provider(new AgentProvider("Huawei", "https://www.huawei.com"))
            .version("1.0.0")
            .capabilities(AgentCapabilities.builder()
                    .streaming(true)
                    .pushNotifications(false)
                    .extendedAgentCard(false)
                    .extensions(List.of(
                            AgentExtension.builder()
                                    .uri(TASK_T_EXT_URI)
                                    .description("Extension of structured prompt TASK-T requests.")
                                    .required(false)
                                    .build(),
                            AgentExtension.builder()
                                    .uri(NOTIFICATION_T_EXT_URI)
                                    .description("Extension of structured prompt Notification-T requests.")
                                    .required(false)
                                    .build()))
                    .build())
            .defaultInputModes(List.of("application/json", "text/plain"))
            .defaultOutputModes(List.of("application/json", "text/plain"))
            .skills(List.of(AgentSkill.builder()
                    .id("ran-incident-subscription")
                    .name("Incident Reporting")
                    .description("Supports Incident reporting and provides intelligent fault identification and diagnosis capabilities")
                    .tags(List.of("Incident Reporting"))
                    .examples(List.of(
                            "## Subscription Description\nBased on the following <Notification Topic>, <Subscribe Condition>, <Notification Data Format>, and <Expected Output> information, complete the network-side intelligent fault Incident subscription and reporting task.\n## Notification Topic\nThe name of this topic is \"incident\"\n## Subscribe Condition\nFault level is \"high\"\n## Notification Data Format\nReport Incident data via DataPart\n## Expected Output\n1. Subscription result, success or failure\n2. Reason for subscription failure (optional)"))
                    .build()))
            // The URL ends with "/"; a2a-java RestTransport appends message:send / message:stream to it
            .supportedInterfaces(List.of(
                    new AgentInterface("HTTP+JSON", "http://127.0.0.1:26335/", "", "1.0")))
            .build();
}
```

- Reference server AgentCard JSON message:

```json
{
  "agentCards": [
    {
      "name": "RAN Domain Agent",
      "description": "RAN Domain Agent",
      "provider": {
        "organization": "Huawei",
        "url": "https://www.huawei.com"
      },
      "version": "1.0.0",
      "capabilities": {
        "streaming": true,
        "pushNotifications": false,
        "extendedAgentCard": false,
        "extensions": [
          {
            "description": "Extension of structured prompt TASK-T requests.",
            "required": false,
            "uri": "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Task-T/v1"
          },
          {
            "description": "Extension of structured prompt Notification-T requests.",
            "required": false,
            "uri": "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Notification-T/v1"
          }
        ]
      },
      "defaultInputModes": [
        "application/json",
        "text/plain"
      ],
      "defaultOutputModes": [
        "application/json",
        "text/plain"
      ],
      "skills": [
        {
          "id": "ran-incident-subscription",
          "name": "Incident Reporting",
          "description": "Supports Incident reporting and provides intelligent fault identification and diagnosis capabilities",
          "tags": [
            "Incident Reporting"
          ],
          "examples": [
            "## Subscription Description\\nBased on the following \<Notification Topic\>, \<Subscribe Condition\>, \<Notification Data Format\>, and \<Expected Output\> information, complete the network-side intelligent fault Incident subscription and reporting task.\\n## Notification Topic\\nThe name of this topic is \\\"incident\\\"\\n## Subscribe Condition\\nFault level is \\\"high\\\"\\n## Notification Data Format\\nReport Incident data via DataPart\\n## Expected Output\\n1. Subscription result, success or failure\\n2. Reason for subscription failure (optional)"
          ],
          "inputModes": [
            "application/json",
            "text/plain"
          ],
          "outputModes": [
            "application/json",
            "text/plain"
          ]
        }
      ],
      "securitySchemes": {
        "bearerAuth": {
          "httpAuthSecurityScheme": {
            "scheme": "Bearer",
            "description": "Query the accessSession through the login API with the username and password, and then use the accessSession for bearer authentication."
          }
        }
      },
      "securityRequirements": [],
      "supportedInterfaces": [
        {
          "protocolBinding": "JSONRPC",
          "url": "https://10.xx.xx.xx:27417/a2a/v1",
          "tenant": "",
          "protocolVersion": "1.0"
        },
        {
          "protocolBinding": "HTTP+JSON",
          "url": "https://10.xx.xx.xx:27417/a2a/json",
          "tenant": "",
          "protocolVersion": "1.0"
        }
      ]
    }
  ]
}
```

#### Step6-Step7 Receive and Validate the Message on the Server

When the server is hosted by a2a-java, protocol parsing, task creation, and event queue management are handled by the SDK. The business side implements the official `AgentExecutor` interface: in the `execute` callback, take the Notification-T subscription message out of the message `metadata` field (keyed by the extension URI), pass it to `A2ATServer.validateNotificationPromptAndDataFilling` for validation and subscription-parameter extraction, and push task status and result events through `AgentEmitter`:

```java
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.openan.a2at.sdk.core.model.FilledParamData;
import net.openan.a2at.sdk.core.validation.ContentValidationException;
import net.openan.a2at.sdk.server.A2ATServer;
import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.server.agentexecution.RequestContext;
import org.a2aproject.sdk.server.tasks.AgentEmitter;
import org.a2aproject.sdk.spec.A2AError;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.TextPart;

public final class ServiceRecoverySubscriptionExecutor implements AgentExecutor {

    private static final String NOTIFICATION_T_EXT_URI =
            "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Notification-T/v1";

    private static final String NOTIFICATION_TEMPLATE_URI =
            "Notification-T/network-layer/service-recovery/v1";

    private static final Map<String, Object> NOTIFICATION_PARAM_SCHEMA = Map.of(
            "type", "object",
            "properties", Map.of(
                    "topic", Map.of("type", "string", "description", "Subscription topic (required). The name of the event topic to subscribe to."),
                    "subscriptionCondition", Map.of(
                            "type", "string", "description", "Subscription condition (optional). The description of the condition to subscribe to."),
                    "notificationDataFormat", Map.of(
                            "type", "string", "description", "Notification data format (required). The description of the notification data format to report.")),
            "required", List.of("topic", "notificationDataFormat"));

    private final A2ATServer server;

    public ServiceRecoverySubscriptionExecutor(A2ATServer server) {
        this.server = server;
    }

    @Override
    public void execute(RequestContext requestContext, AgentEmitter agentEmitter) throws A2AError {
        // 1) Take the A2A-T extension message out of the message metadata (keyed by the extension URI)
        String processedPrompt = extractPrompt(requestContext.getMessage());
        if (processedPrompt.isBlank()) {
            agentEmitter.reject(statusMessage(requestContext, "missing A2A-T notification prompt"));
            return;
        }
        agentEmitter.submit(statusMessage(requestContext,
                "Subscription accepted, starting service recovery event reporting task"));

        // 2) Use the SDK capability to validate the Notification-T subscription message and extract the subscription parameters per the schema
        Map<String, Object> filledParams;
        try {
            FilledParamData checkResult = server.validateNotificationPromptAndDataFilling(
                    processedPrompt, NOTIFICATION_PARAM_SCHEMA, NOTIFICATION_TEMPLATE_URI);
            filledParams = checkResult.data();
        } catch (ContentValidationException error) {
            // Validation failed; the exception carries code, message, and the per-slot details from errors()
            agentEmitter.reject(statusMessage(requestContext,
                    "Notification prompt validation failed: " + error.getCode() + ": " + error.getMessage()));
            return;
        }

        // 3) Validation passed; establish the subscription per the extracted subscription parameters
        //    (topic/subscriptionCondition/notificationDataFormat) and report service recovery events
        //    (event fields taken from the sample a2a-t-sample/.../service-recovery/server/mock-event-data.json;
        //    the "service recovery plan details" field is long and omitted here)
        agentEmitter.startWork(statusMessage(requestContext,
                "Subscribed to [" + filledParams.get("topic") + "], service recovery event reporting in progress"));
        agentEmitter.addArtifact(
                List.of(new DataPart(Map.of(
                        "serviceManagement.ServiceRecoveryEvent", Map.of(
                                "service recovery plan execution status", "finished",
                                "complaint diagnosis task serial number", "9de168c0-6179-4778-8b72-4279582c0a3f",
                                "OSS-side event serial number", "event-id-202606250128",
                                "access port name", "P781-SZ-PTN7900-23-TPA1EG24-17",
                                "whether OMC automatic recovery is authorized", "yes",
                                "service recovery plan name", "tunnel tuning",
                                "service recovery plan execution end time", "2026-05-11T08:21:46Z")))),
                "serviceManagement.ServiceRecoveryEvent",
                "Service recovery event artifact",
                null);
        agentEmitter.complete(statusMessage(requestContext,
                "Service recovery notification reporting finished, subscription task completed"));
    }

    @Override
    public void cancel(RequestContext requestContext, AgentEmitter agentEmitter) throws A2AError {
        agentEmitter.cancel();
    }

    private static String extractPrompt(Message message) {
        if (message == null || message.metadata() == null) {
            return "";
        }
        Object prompt = message.metadata().get(NOTIFICATION_T_EXT_URI);
        return prompt == null ? "" : String.valueOf(prompt);
    }

    private static Message statusMessage(RequestContext requestContext, String text) {
        return Message.builder()
                .messageId(UUID.randomUUID().toString())
                .contextId(requestContext.getContextId())
                .taskId(requestContext.getTaskId())
                .role(Message.Role.ROLE_AGENT)
                .parts(List.of(new TextPart(text)))
                .build();
    }
}
```

#### Step8 Fill in the A2A Response Headers and Return the Response

| Header | Direction | Required | Value |
| ------ | --------- | -------- | ----- |
| `A2A-Extensions` | Response header | Required when using A2A-T | List of extension URIs (comma-separated) actually engaged by the server |

When the server is hosted by the a2a-java REST transport, the protocol layer (validation of the protocol version and extension declarations in requests, task and event management, and SSE streaming responses) is handled by the SDK transport layer; the business side only needs to push task status and result events through `AgentEmitter`. If the business system implements its own HTTP hosting, it must fill in the `A2A-Extensions` header in responses as shown in the table above.

#### Complete Sample Server Code

The server exposes the AgentCard and the AgentExecutor to a2a-java through CDI producers, registers the AgentCard with the registry center at startup, and completes A2A-T message extraction, validation, and business execution in the `AgentExecutor`. The complete code is as follows:

```java
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.enterprise.inject.Produces;
import net.openan.a2at.sdk.core.model.FilledParamData;
import net.openan.a2at.sdk.core.validation.ContentValidationException;
import net.openan.a2at.sdk.server.A2ATServer;
import org.a2aproject.sdk.server.PublicAgentCard;
import org.a2aproject.sdk.server.agentexecution.AgentExecutor;
import org.a2aproject.sdk.server.agentexecution.RequestContext;
import org.a2aproject.sdk.server.tasks.AgentEmitter;
import org.a2aproject.sdk.spec.A2AError;
import org.a2aproject.sdk.spec.AgentCapabilities;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.AgentExtension;
import org.a2aproject.sdk.spec.AgentInterface;
import org.a2aproject.sdk.spec.AgentProvider;
import org.a2aproject.sdk.spec.AgentSkill;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.TextPart;

@ApplicationScoped
public class ServerSample {

    private static final String TASK_T_EXT_URI =
            "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Task-T/v1";
    private static final String NOTIFICATION_T_EXT_URI =
            "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Notification-T/v1";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // 1) CDI producer: expose the server AgentCard to a2a-java (same definition as the server sample AgentCard in the 1.4.4 prerequisites)
    @Produces
    @PublicAgentCard
    public AgentCard agentCard() {
        return AgentCard.builder()
                .name("RAN Domain Agent")
                .description("RAN Domain Agent")
                .provider(new AgentProvider("Huawei", "https://www.huawei.com"))
                .version("1.0.0")
                .capabilities(AgentCapabilities.builder()
                        .streaming(true)
                        .pushNotifications(false)
                        .extendedAgentCard(false)
                        .extensions(List.of(
                                AgentExtension.builder()
                                        .uri(TASK_T_EXT_URI)
                                        .description("Extension of structured prompt TASK-T requests.")
                                        .required(false)
                                        .build(),
                                AgentExtension.builder()
                                        .uri(NOTIFICATION_T_EXT_URI)
                                        .description("Extension of structured prompt Notification-T requests.")
                                        .required(false)
                                        .build()))
                        .build())
                .defaultInputModes(List.of("application/json", "text/plain"))
                .defaultOutputModes(List.of("application/json", "text/plain"))
                .skills(List.of(AgentSkill.builder()
                        .id("ran-incident-subscription")
                        .name("Incident Reporting")
                        .description("Supports Incident reporting and provides intelligent fault identification and diagnosis capabilities")
                        .tags(List.of("Incident Reporting"))
                        .examples(List.of(
                                "## Subscription Description\nBased on the following <Notification Topic>, <Subscribe Condition>, <Notification Data Format>, and <Expected Output> information, complete the network-side intelligent fault Incident subscription and reporting task.\n## Notification Topic\nThe name of this topic is \"incident\"\n## Subscribe Condition\nFault level is \"high\"\n## Notification Data Format\nReport Incident data via DataPart\n## Expected Output\n1. Subscription result, success or failure\n2. Reason for subscription failure (optional)"))
                        .build()))
                // The URL ends with "/"; a2a-java RestTransport appends message:send / message:stream to it
                .supportedInterfaces(List.of(
                        new AgentInterface("HTTP+JSON", "http://127.0.0.1:26335/", "", "1.0")))
                .build();
    }

    // 2) CDI producer: initialize the A2A-T server and wire it into the AgentExecutor
    @Produces
    public AgentExecutor agentExecutor() {
        return new ServiceRecoverySubscriptionExecutor(new A2ATServer(Path.of("server.env")));
    }

    // 3) Register the server AgentCard with the registry center at startup (the address depends on the actual deployment)
    void registerOnStartup(@Observes StartupEvent event) throws Exception {
        String payload = MAPPER.writeValueAsString(Map.of("agentCards", List.of(agentCard())));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://{ip:port}/rest/v1/registry-center/agent-cards"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        HttpResponse<String> response = HttpClient.newHttpClient()
                .send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 201) {
            throw new IllegalStateException("AgentCard registration failed: " + response.statusCode());
        }
    }

    // 4) A2A-T task executor: receive the Notification-T subscription message, validate it, and extract parameters
    //    (same implementation as 1.4.4 Step6-Step7)
    static final class ServiceRecoverySubscriptionExecutor implements AgentExecutor {

        private static final String NOTIFICATION_T_EXT_URI =
                "https://projects.tmforum.org/a2aproject/telecommunication/extensions/Notification-T/v1";

        private static final String NOTIFICATION_TEMPLATE_URI =
                "Notification-T/network-layer/service-recovery/v1";

        // Parameter extraction schema (same as a2a-t-sample/src/main/resources/sample/service-recovery/server/schema.json)
        private static final Map<String, Object> NOTIFICATION_PARAM_SCHEMA = Map.of(
                "type", "object",
                "properties", Map.of(
                        "topic", Map.of("type", "string", "description", "Subscription topic (required). The name of the event topic to subscribe to."),
                        "subscriptionCondition", Map.of(
                                "type", "string", "description", "Subscription condition (optional). The description of the condition to subscribe to."),
                        "notificationDataFormat", Map.of(
                                "type", "string", "description", "Notification data format (required). The description of the notification data format to report.")),
                "required", List.of("topic", "notificationDataFormat"));

        private final A2ATServer server;

        ServiceRecoverySubscriptionExecutor(A2ATServer server) {
            this.server = server;
        }

        @Override
        public void execute(RequestContext requestContext, AgentEmitter agentEmitter) throws A2AError {
            // 4.1) Take the A2A-T extension message out of the message metadata (keyed by the extension URI)
            String processedPrompt = extractPrompt(requestContext.getMessage());
            if (processedPrompt.isBlank()) {
                agentEmitter.reject(statusMessage(requestContext, "missing A2A-T notification prompt"));
                return;
            }
            agentEmitter.submit(statusMessage(requestContext,
                    "Subscription accepted, starting service recovery event reporting task"));

            // 4.2) Use the SDK capability to validate the Notification-T subscription message and extract the subscription parameters per the schema
            Map<String, Object> filledParams;
            try {
                FilledParamData checkResult = server.validateNotificationPromptAndDataFilling(
                        processedPrompt, NOTIFICATION_PARAM_SCHEMA, NOTIFICATION_TEMPLATE_URI);
                filledParams = checkResult.data();
            } catch (ContentValidationException error) {
                // Validation failed; the exception carries code, message, and the per-slot details from errors()
                agentEmitter.reject(statusMessage(requestContext,
                        "Notification prompt validation failed: " + error.getCode() + ": " + error.getMessage()));
                return;
            }

            // 4.3) Validation passed; establish the subscription per the extracted subscription parameters
            //      (topic/subscriptionCondition/notificationDataFormat) and report service recovery events
            //      (event fields taken from the sample a2a-t-sample/.../service-recovery/server/mock-event-data.json;
            //      the "service recovery plan details" field is long and omitted here)
            agentEmitter.startWork(statusMessage(requestContext,
                    "Subscribed to [" + filledParams.get("topic") + "], service recovery event reporting in progress"));
            agentEmitter.addArtifact(
                    List.of(new DataPart(Map.of(
                            "serviceManagement.ServiceRecoveryEvent", Map.of(
                                    "service recovery plan execution status", "finished",
                                    "complaint diagnosis task serial number", "9de168c0-6179-4778-8b72-4279582c0a3f",
                                    "OSS-side event serial number", "event-id-202606250128",
                                    "access port name", "P781-SZ-PTN7900-23-TPA1EG24-17",
                                    "whether OMC automatic recovery is authorized", "yes",
                                    "service recovery plan name", "tunnel tuning",
                                    "service recovery plan execution end time", "2026-05-11T08:21:46Z")))),
                    "serviceManagement.ServiceRecoveryEvent",
                    "Service recovery event artifact",
                    null);
            agentEmitter.complete(statusMessage(requestContext,
                    "Service recovery notification reporting finished, subscription task completed"));
        }

        @Override
        public void cancel(RequestContext requestContext, AgentEmitter agentEmitter) throws A2AError {
            agentEmitter.cancel();
        }

        private static String extractPrompt(Message message) {
            if (message == null || message.metadata() == null) {
                return "";
            }
            Object prompt = message.metadata().get(NOTIFICATION_T_EXT_URI);
            return prompt == null ? "" : String.valueOf(prompt);
        }

        private static Message statusMessage(RequestContext requestContext, String text) {
            return Message.builder()
                    .messageId(UUID.randomUUID().toString())
                    .contextId(requestContext.getContextId())
                    .taskId(requestContext.getTaskId())
                    .role(Message.Role.ROLE_AGENT)
                    .parts(List.of(new TextPart(text)))
                    .build();
        }
    }
}
```

Configure the service listening address in `src/main/resources/application.properties`:

```properties
quarkus.http.host=127.0.0.1
quarkus.http.port=26335
```

Start the server:

```bash
mvn clean package
java -jar target/quarkus-app/quarkus-run.jar
```

After startup, the server will:

1. Register the AgentCard with the registry center.
2. Start the A2A REST service hosted by a2a-java (`message:send` / `message:stream`).
3. Wait for client requests, validate the A2A-T prompt in the `AgentExecutor`, execute the business, and push task events.

> This example completes the task within a single `execute()` call (the task enters a terminal state after `complete()`): in `message:send` synchronous mode, the client gets the aggregated final Task in one HTTP response (intermediate states are persisted only on the server); in `message:stream` streaming mode, the client receives WORKING, artifact, and COMPLETED events frame by frame. For a long-running subscription-reporting task (looping `addArtifact` without calling `complete`), refer to the `subscribe_incident` use case in `a2a-t-sample`.
>
> This sample is hosted by the official a2a-java REST reference server (Quarkus). The `a2a-t-sample` module of this repository also provides a Quarkus-free embedded end-to-end sample (a real HTTP+JSON/REST streaming pipeline, plus negotiation and authorization scenarios); see [a2a-t-sample/README.zh-CN.md](../../a2a-t-sample/README.zh-CN.md).

### 1.4.5 Dependency Versions and Conflict Troubleshooting

1. Inspect the resolved versions with `mvn dependency:tree -Dincludes=org.a2aproject.sdk`; all modules should share one version.
2. Maven resolves conflicts by "nearest wins": a version declared directly in your project usually overrides the one brought in transitively; the SDK does not correct it automatically.
3. Mixed versions across client/transport/spec/server modules can cause `NoSuchMethodError` or `NoClassDefFoundError` at runtime. Fixes: drop your own a2a-java version declarations and use the aggregator's version; or import the official `a2a-java-sdk-bom` (`a2a-java-sdk-reference-bom` when using the Quarkus reference server) in `dependencyManagement`; or fall back to plain `a2a-t-client` / `a2a-t-server` and manage all a2a-java dependencies yourself.
4. Recommended in CI: run the `dependency:tree` command above and fail on mixed versions, or enable the maven-enforcer-plugin `dependencyConvergence` rule.
5. Gradle picks the highest version by default instead of nearest-wins; verify separately.

## 1.5 Loading Custom Templates

### 1.5.1 Background

When generating and validating A2A-T prompts, the SDK relies on three kinds of prompt resources: the scenario catalog (scenarios), slot definitions (slots), and template bodies (templates). The built-in resources are packaged in the `a2a-t-resources` jar and loaded from the classpath by default. When a business needs its own scenario templates (for example, adding business scenarios, or adjusting template wording or slot constraints), it can switch the resource source to `local_file` and load custom templates from a local directory — no SDK repackaging required.

**The capability boundary of custom templates is as follows**:

| Resource | `local_file` mode | `classpath` mode |
| --- | --- | --- |
| Business templates/slots/scenarios (templates/slots/scenarios of Task-T, Notification-T, Authorization-T) | Local-first, falls back to built-in when missing (overlay) | Built-in resources |
| Negotiation templates (fixed Negotiation-T set) and the negotiation vocabulary (negotiation-vocabulary) | Loaded from the classpath; not customizable | Built-in resources |
| LLM instruction prompts (prompts directory) | Loaded from the classpath; not customizable | Built-in resources |

**Key constraints**:

1. **Construction-time validation**: `A2ATClient` and `A2ATServer` validate the prompt-resource configuration at construction time. In `local_file` mode, construction fails immediately with a clear error message when `A2AT_PROMPT_RESOURCE_LOCAL_ROOT_DIR` is unset, the path does not exist, or the path is not a directory.
2. **Initialization loading**: at construction time, the SDK reads all content under `templates/`, `slots/`, and `scenarios/` of the local root directory once into a read-only snapshot and no longer accesses the file system at runtime; after modifying local files, the SDK process must be restarted for the changes to take effect.
3. **Local-first overlay with built-in fallback**: in `local_file` mode, business content (templates/slots/scenarios of Task-T/Notification-T/Authorization-T) is read from the local root when present and falls back to the built-in classpath copy when missing; an error is only raised when both are missing. Customers therefore only place the templates they override or add — no need to copy the whole built-in tree — and `scenarios/{language}/scenarios.json` is no longer required (a local root without a scenario catalog falls back to the built-in one). Each resource path warns once (deduplicated by path) the first time it falls back to a built-in copy.

### 1.5.2 Implementation Steps

#### Step1 Prepare the local resource root directory

Following the directory structure of `a2a-t-resources/src/main/resources/prompt_resources`, place resource files under the local root directory as needed:

```text
<local resource root>/
├── templates/
│   └── <Extension-T>/<scenario path>/v1/<language>/template.md
│       e.g. templates/Task-T/network-layer/ran-energy-saving/v1/en-US/template.md
├── slots/
│   └── <Extension-T>/<scenario path>/v1/<language>/slot.json
└── scenarios/
    └── <language>/scenarios.json
```

Notes:

1. `<Extension-T>` supports `Task-T`, `Notification-T`, and `Authorization-T`; the template version segment is fixed at `v1`; the built-in languages are `zh-CN` and `en-US`.
2. `<scenario path>` is configured as `network-layer/<scenario code>`, e.g. `network-layer/ran-energy-saving`;
3. If the local root directory contains `prompts/`, `templates/Negotiation-T/`, or `negotiation-vocabulary/` directories, they are ignored at construction time with a warning log (these resources are loaded from the classpath).

#### Step2 Write the resource files

**Template body template.md**: a Markdown file that references slots with `{{slot name}}` placeholders, for example:

```markdown
## Operation Type

{{Operation Type}} (required)
```

**Slot definition slot.json**: in JSON Schema (draft 2020-12) format; declare the type, `description`, and `examples` of each slot via `properties`, and optionally use the extension field `x-a2at-value-constraint` to add value constraints (used by LLM extraction and semantic validation), for example:

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "additionalProperties": false,
  "properties": {
    "Operation Type": {
      "type": "string",
      "description": "Provide the operation type. Allowed values: create, modify",
      "examples": ["create"],
      "x-a2at-value-constraint": "Allowed values: create, modify"
    }
  }
}
```

**Scenario catalog scenarios.json**: the top level is a `scenarios` array; each entry contains `scenario_code`, `scenario_name`, `description`, and `example` fields, for example:

```json
{
  "scenarios": [
    {
      "scenario_code": "ran-energy-saving",
      "scenario_name": "Energy-efficiency optimization task dispatch",
      "description": "Used to generate A2A-T task requests for energy-efficiency optimization tasks in telecom network management systems.",
      "example": "Reduce the energy consumption of the Songshan Lake campus by 30% while ensuring a rate guarantee of no less than 10Mbps."
    }
  ]
}
```

#### Step3 Configure the resource source

Edit `client.env` (`server.env` on the server side), or set the same-named OS environment variables, to switch the resource source to local files and specify the root directory:

```properties
A2AT_LANGUAGE=en-US
A2AT_PROMPT_SOURCE_TYPE=local_file
A2AT_PROMPT_RESOURCE_LOCAL_ROOT_DIR=/opt/a2at/prompt_resources
```

Notes:

1. `A2AT_PROMPT_SOURCE_TYPE` takes `classpath` (default) or `local_file`; any other value reports `Unsupported prompt source type` at construction time.
2. In `local_file` mode, `A2AT_PROMPT_RESOURCE_LOCAL_ROOT_DIR` is required: when unset, an error is reported prompting you to set `A2AT_PROMPT_RESOURCE_LOCAL_ROOT_DIR`; assembly also fails when the path does not exist or is not a directory.
3. When a `.env` file is loaded, a relative local root is resolved against that file's directory; when no file is loaded, it is resolved against the process working directory. Absolute paths are recommended.
4. In `classpath` mode, a configured local root directory is ignored: the generation/validation path logs a warning, while the template-query path ignores it silently.
5. Business content is local-first with built-in fallback: a `template.md`, `slot.json` or `scenarios.json` missing from the local root falls back to the built-in classpath copy (each resource path warns once about the fallback); `scenarios.json` may be omitted entirely.

**templateUri mapping**

The `generateTaskPromptFromText` API skips scenario recognition; the template is explicitly specified by the caller via `templateUri`. `templateUri` maps one-to-one to the local directory, with the following mapping rule:

```text
Local file: <local resource root>/templates/<extensionName>/<pathSegments>/<templateVersion>/<language>/template.md
templateUri: <extensionName>/<pathSegments>/<templateVersion>
```

For example, when the local file is `<local resource root>/templates/Task-T/network-layer/site-inspection/v1/en-US/template.md`, the corresponding `templateUri` is `Task-T/network-layer/site-inspection/v1`.

```java
import net.openan.a2at.sdk.core.model.MetadataContent;

// The facade takes the raw URI string directly
MetadataContent metadata = client.generateTaskPromptFromText(
        "Please perform an on-site inspection of station xx, focusing on alarms and performance metrics",
        "Task-T/network-layer/site-inspection/v1");
```

Facade failure policy for `templateUri`: a null template URI throws `NullPointerException`; a blank or malformed URI (fewer than three segments, or a segment that is not simple) throws `IllegalArgumentException` with the message `Unparseable template URI: <input>`.

To override a built-in template (e.g. `StandardTemplates.PRIVATE_LINE_COMPLAINT_URI`), place `template.md` and `slot.json` at the same relative path under the local root directory and keep using the original constant in the code. In `local_file` mode business templates are local-first with built-in fallback: the local copy is read when present, otherwise the built-in classpath copy is used; the API throws `PromptGenerationException` with the error code `template.not_found` only when a `templateUri` exists neither locally nor built-in.

#### Step4 Verification and troubleshooting

After starting the client or server, confirm and troubleshoot as follows:

1. **Missing resources**: when a template is not found, the generation path throws `PromptGenerationException` and the validation path throws `ContentValidationException`, both with the error code `template.not_found`; the exception message contains the expected file path — complete the directory structure as prompted.
2. **Content not updated**: changes to local files do not take effect without restarting the process; restart the SDK process and construct again.
3. **Negotiation and LLM resources are not customizable**: `Negotiation-T` templates support only the built-in fixed set; negotiation template URIs outside the set are skipped with a warning.

## 1.6 Logging Configuration and Integration Guide

### 1.6.1 Logging Mechanism Overview

The SDK's LLM call logs are emitted through SLF4J on a **dedicated logger** `net.openan.a2at.sdk.llm.call`, decoupled from the application's other logs so the level can be controlled and filtered independently:

| Log category | Level | Content | Controlled by the switch? |
| --- | --- | --- | --- |
| Call summary logs (`llm_call event=request` / `event=response` / `event=error`) | DEBUG | Timestamp, model, message count/character count, elapsed time (`elapsed_ms`), input/output/total tokens (`prompt_tokens`/`completion_tokens`/`total_tokens`), response content length (`content_chars`), `response_id`; **no payload content** | No; emitted at DEBUG level regardless |
| Full payload logs (`llm_call event=request_body` / `event=response_body`) | DEBUG | Full request messages and response content, **no truncation** | Yes; controlled by `A2AT_LLM_DETAIL_LOG_ENABLED`, default off |

Summary log example:

```text
llm_call event=response ts=2026-09-14T08:12:36.012Z provider=openai model=deepseek-v3 elapsed_ms=2556.4 prompt_tokens=512 completion_tokens=120 total_tokens=632 content_chars=344 response_id=chatcmpl-abc123
```

Key points:

1. **No payload is printed by default**: `A2AT_LLM_DETAIL_LOG_ENABLED` defaults to `false`; summary logs are only visible when the embedding application enables DEBUG for the dedicated logger, so production INFO/WARN defaults produce no new output from the SDK.
2. **Two-level control**: first set the level of `net.openan.a2at.sdk.llm.call` to DEBUG through the application's logging framework (controls whether summary logs are visible), then optionally set `A2AT_LLM_DETAIL_LOG_ENABLED=true` (controls whether full payloads are printed).
3. **Risk warning**: enabling the switch prints detailed LLM interaction content, which may expose sensitive information (business templates, slots, negotiation messages, model responses, etc.) or consume large amounts of log space. Use it **only during the project DEBUG phase and keep it disabled in production**.

### 1.6.2 Configuration

Add the following to `client.env` / `server.env`:

```properties
# Whether to print the full LLM request and response payloads (no truncation). Defaults to
# false. WARNING: enabling this prints detailed LLM interaction content, which may expose
# sensitive information and consume large amounts of log space; use ONLY during project
# debugging and keep it disabled in production.
A2AT_LLM_DETAIL_LOG_ENABLED=false
```

| Value | Behavior |
| --- | --- |
| `false` (default, unset, or blank) | Full request/response payloads are not printed |
| `true` | Full payloads are appended to the DEBUG-level logs, without truncation |

Values are case-insensitive; any other invalid value is recorded as a configuration parse error and the SDK construction throws `LLMConfigError`.

### 1.6.3 Integration Configuration Guide

Viewing the LLM call logs requires the embedding application's cooperation (recommended only in debugging environments). The log level (logger) and the output destination/rotation (appender) are two layers of the logging configuration: the level decides which log events are produced, and the appender decides which file the events are written to and how they roll. Complete examples for common frameworks (level + output path + rotation):

**logback (logback.xml / logback-spring.xml)**

```xml
<configuration>
    <!-- 1. Dedicated file output for LLM call logs: path + size/time-based rotation -->
    <appender name="LLM_CALL_FILE" class="ch.qos.logback.core.rolling.RollingFileAppender">
        <!-- Output path -->
        <file>logs/llm-call.log</file>
        <!-- Rotation: 100MB per file, roll by day and index, keep 7 days, 2GB total cap -->
        <rollingPolicy class="ch.qos.logback.core.rolling.SizeAndTimeBasedRollingPolicy">
            <fileNamePattern>logs/llm-call.%d{yyyy-MM-dd}.%i.log.gz</fileNamePattern>
            <maxFileSize>100MB</maxFileSize>
            <maxHistory>7</maxHistory>
            <totalSizeCap>2GB</totalSizeCap>
        </rollingPolicy>
        <encoder>
            <pattern>%d{yyyy-MM-dd HH:mm:ss.SSS} %-5level %msg%n</pattern>
        </encoder>
    </appender>

    <!-- 2. Dedicated logger: DEBUG (summary and payload lines are both DEBUG); additivity=false
         keeps the lines out of the console appender -->
    <logger name="net.openan.a2at.sdk.llm.call" level="DEBUG" additivity="false">
        <appender-ref ref="LLM_CALL_FILE"/>
    </logger>

    <!-- 3. Keep the application root level at INFO; the console only carries business logs -->
    <root level="INFO">
        <appender-ref ref="CONSOLE"/>
    </root>
</configuration>
```

**Spring Boot (application.yml, Spring Boot 2.4+)**

```yaml
logging:
  level:
    net.openan.a2at.sdk.llm.call: DEBUG
  # Output path and rotation (applies to Spring Boot's default file appender)
  file:
    name: logs/llm-call.log
  logback:
    rollingpolicy:
      max-file-size: 100MB
      max-history: 7
      total-size-cap: 2GB
```

Note: this configuration writes **all** application logs (including LLM call logs) to `logs/llm-call.log` and rotates them per the policy above; `application.yml` cannot assign a dedicated file per logger. To keep LLM call logs in a separate file, add a `logback-spring.xml` (Spring Boot integrates logback by default) and reuse the logback example above.

**Quarkus (application.properties)**

```properties
# Level
quarkus.log.category."net.openan.a2at.sdk.llm.call".level=DEBUG
# Write only to the dedicated file handler; do not bubble up to the console
quarkus.log.category."net.openan.a2at.sdk.llm.call".use-parent-handlers=false
# Dedicated file handler: output path
quarkus.log.handler.file.llm-call.enable=true
quarkus.log.handler.file.llm-call.path=logs/llm-call.log
# Rotation: roll daily, keep the latest 7 files
quarkus.log.handler.file.llm-call.rotation.file-suffix=.yyyy-MM-dd
quarkus.log.handler.file.llm-call.rotation.max-backup-index=7
# Bind the logger to the dedicated file handler
quarkus.log.category."net.openan.a2at.sdk.llm.call".handlers=llm-call
```

> Note: the SDK only produces log events and never configures output destinations; both the output path and the rotation policy are entirely decided by the embedding application's appender (the examples above are recommendations). When `A2AT_LLM_DETAIL_LOG_ENABLED` is enabled, every LLM call prints full payloads — set a per-file size cap and a retention window as shown to avoid filling up the disk. If the application provides no SLF4J binding (e.g. logback/log4j2), the log events are discarded with only a single "No SLF4J providers were found" warning.

## 1.7 Observability Integration Guide

### 1.7.1 Capability Overview

Purpose: answer the question "what happened inside the SDK" during joint debugging and O&M — which client/server call ran, how long it took, how many tokens the LLM call consumed, and how many rounds a negotiation went through before converging. The SDK's observability module (`a2a-t-observability`) is based on OpenTelemetry (the industry-standard observability data framework) and records the SDK call process. The recorded data falls into three categories:

| Data type | Description | Typical use |
| --- | --- | --- |
| Traces | Each `A2ATClient` / `A2ATServer` method call is one record (span); manual records opened in business code are joined with them into one trace | Troubleshoot "which call is slow or failing" and confirm the call sequence |
| Metrics | Time-aggregated values, such as the LLM input/output token usage and the number of negotiation rounds to convergence | Observe overall trends and configure alerts |
| Logs | Structured records (JSON) of key events, automatically carrying the trace identity | Look up the detailed messages of one call by the trace identity |

Integration: **call `ObservabilitySetup.ensureConfigured` once at process start, and pass one `SdkOperationSpans` instance when constructing `A2ATClient` / `A2ATServer`**; afterwards the SDK records the data above automatically — no business code changes and no hand-written OpenTelemetry code are needed. Without a data collection endpoint, the records go to the console as JSON lines (directly visible during joint debugging); with an endpoint configured, they are exported over OTLP to an OpenTelemetry collector and viewed in a backend (such as Jaeger).

Notes:

1. Observability is an optional capability delivered as the standalone Maven module `a2a-t-observability`; without the dependency the SDK behavior is unaffected.
2. The observability logic has zero impact on the business flow: a recording failure only produces a warning log and never interrupts request processing; it can be switched off entirely or per data type.
3. Difference from section 1.6: section 1.6 covers the SDK-internal LLM call logs (for prompt tuning), while this section covers the SDK call chain, whose data can be exported to a unified observability backend.
4. Current scope: this module records SDK client/server calls, LLM token usage, and negotiation rounds. Automatic recording on the A2A transport (request entry records, per-event streaming records, trace-context propagation over request headers) ships in the follow-up module `a2a-t-observability-a2a`.

### 1.7.2 Integration Steps

#### Step1 Add the Dependency

The observability code ships as the standalone module `a2a-t-observability`; the OpenTelemetry SDK and the OTLP exporter it assembles at runtime are separate dependencies — without them the initialization detects their absence, logs one warning, and stays inactive (no records are produced and the business flow is unaffected). With the BOM imported (see 1.4.3 Step1), add:

```xml
<!-- A2A-T observability module (compiles against the OpenTelemetry API only) -->
<dependency>
    <groupId>net.openan.a2a-t.sdk</groupId>
    <artifactId>a2a-t-observability</artifactId>
</dependency>

<!-- OpenTelemetry SDK and OTLP exporter: runtime components assembled by the module -->
<dependency>
    <groupId>io.opentelemetry</groupId>
    <artifactId>opentelemetry-sdk</artifactId>
    <version>1.64.0</version>
</dependency>
<dependency>
    <groupId>io.opentelemetry</groupId>
    <artifactId>opentelemetry-exporter-otlp</artifactId>
    <version>1.64.0</version>
    <scope>runtime</scope>
</dependency>
```

> If the environment already has the OpenTelemetry components (for example, other observability capabilities are integrated), keep the existing versions and skip the last two dependencies. With only the OpenTelemetry API on the classpath, every entry point stays a no-op.

#### Step2 One-time Initialization

Call the initialization once at process start (for example, at the top of `main`); it assembles the trace/metric/log pipelines from the configuration and registers the global OpenTelemetry instance:

```java
import net.openan.a2at.sdk.observability.A2ATObservabilityConfig;
import net.openan.a2at.sdk.observability.ObservabilitySetup;

ObservabilitySetup.ensureConfigured(A2ATObservabilityConfig.fromEnv());
```

Notes:

1. The call is idempotent: later invocations are no-ops, and if the application has already registered a global OpenTelemetry instance itself, the SDK keeps it and never overrides the existing configuration.
2. Configuration can also be supplied explicitly: `A2ATObservabilityConfig.builder().endpoint(...).serviceName(...).build()` (explicit builder values take precedence over environment variables), or `A2ATObservabilityConfig.fromMap(map)` with the entries of the process `.env` file. For the complete configuration list, see 1.7.4.

#### Step3 Client and Server Integration

Pass one `SdkOperationSpans` instance (the SDK's `TelemetryHook` implementation) when constructing the client and the server; every public method of the constructed instance is then observed automatically:

```java
import net.openan.a2at.sdk.client.A2ATClient;
import net.openan.a2at.sdk.observability.SdkOperationSpans;

A2ATClient client = new A2ATClient(envPath, new SdkOperationSpans());  // pass once at construction; no other business code changes
```

```java
import net.openan.a2at.sdk.server.A2ATServer;
import net.openan.a2at.sdk.observability.SdkOperationSpans;

A2ATServer server = new A2ATServer(envPath, new SdkOperationSpans());
```

After that, each method call (`generateTaskPrompt`, `validateTaskPromptAndDataFilling`, the negotiation entry points, and so on) is recorded as a span named `a2at.sdk.client.{method}` / `a2at.sdk.server.{method}`, and a negotiation that reaches a terminal status (agreed/rejected) reports the converged-rounds metric `a2at.negotiation.total_rounds` automatically. The existing single-argument constructors keep working and behave exactly as before (no records).

#### Step4 LLM Call Integration (Optional)

The client and server methods above call the LLM internally; to record the token usage of those calls (or of any own `LLMClient` usage), wrap the client with `ObservabilityLLMClient`:

```java
import net.openan.a2at.sdk.llm.LLMClient;
import net.openan.a2at.sdk.observability.ObservabilityLLMClient;

LLMClient observed = new ObservabilityLLMClient(delegate);
```

Each `structured(...)` response then records the input/output token usage into the `gen_ai.client.token.usage` histogram (distinguished by the `gen_ai.token.type` attribute); the usage is also stashed for the upcoming protocol-layer records to pick up.

#### Step5 Configure the Data Destination

The observability configuration is read from **OS environment variables** (or from the `.env` entries passed through `A2ATObservabilityConfig.fromMap`). Common settings:

| Environment variable | Default | Description |
| --- | --- | --- |
| `A2AT_OBSERVABILITY_ENABLED` | `true` | Master switch; set to `false` and the module becomes fully transparent, producing no records |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | unset | Data collection endpoint address. When unset, records are printed to the console as JSON lines for direct inspection during joint debugging |
| `OTEL_SERVICE_NAME` (or `A2AT_SERVICE_NAME`) | `a2a-t-agent` | The service name of this process shown in the backend; use different values for the client and the server (`A2AT_SERVICE_NAME` wins when both are set) |
| `A2AT_EXPORTER_PROTOCOL` | `grpc` | Export protocol; `http/protobuf` is also supported |

Without `OTEL_EXPORTER_OTLP_ENDPOINT` configured, the process logs the warning `a2at: no OTLP endpoint configured; using Console exporters (dev mode)` at startup, and every span/metric/log record is printed as one JSON line through the SLF4J logger `net.openan.a2at.sdk.observability.console` for direct inspection. With an endpoint configured, the three signal pipelines export to `<endpoint>` (gRPC) or to `<endpoint>/v1/traces`, `<endpoint>/v1/metrics`, and `<endpoint>/v1/logs` (`http/protobuf`).

#### Step6 Verify the Integration

The repository ships a runnable offline sample (Console mode: client call records, LLM token metrics, manual spans, and the negotiation rounds metric, all printed to the console in one process — no OTLP backend, no real LLM, and no server required); run the sample before integrating into your own project:

```bash
mvn -pl a2a-t-sample compile exec:java -Dexec.mainClass=net.openan.a2at.sample.observability.ObservabilitySampleMain
```

For details, see [a2a-t-sample/observability/README.md](../../a2a-t-sample/observability/README.md).

### 1.7.3 What Gets Recorded Automatically

After integration, no observability code is needed; the SDK records automatically per action:

| Action | What is recorded automatically |
| --- | --- |
| A public method of `A2ATClient` / `A2ATServer` is called (constructed with `SdkOperationSpans`) | One trace record named `a2at.sdk.{role}.{method}` (`role` is `client` or `server`); it ends OK on success and carries the exception with an ERROR status when the call fails |
| A negotiation reaches a terminal status (agreed/rejected) | The converged-rounds metric `a2at.negotiation.total_rounds` (unit `{round}`), carrying the `gen_ai.agent.a2at.extension.name=Negotiation-T`, `negotiation.id`, and `outcome` attributes |
| The LLM is called through an `ObservabilityLLMClient` | The input/output token usage metric `gen_ai.client.token.usage` (unit `{token}`, split by `gen_ai.token.type=input`/`output`) |
| A manual `A2ATSpan` is opened in business code | One span with the given name, parented under the currently active span (see 1.7.5) |

Notes:

1. Trace records are produced only when the trace signal is on; metrics and logs keep working with traces switched off (per-data-type switches in 1.7.4).
2. The attribute keys prefixed with `gen_ai.agent.a2at.` (such as `extension.name`, `task.type`, `negotiation.id`, `notification.topic`) are reserved for A2A-T business attributes; automatic extraction from A2A messages arrives with the protocol-layer module, and business code can already attach the same keys manually (see 1.7.5).

### 1.7.4 Configuration Reference

The observability configuration items are read from OS environment variables (or from the `.env` entries passed through `A2ATObservabilityConfig.fromMap`; explicit `A2ATObservabilityConfig.builder()` values take precedence over both):

| Environment variable | Default | Description |
| --- | --- | --- |
| `A2AT_OBSERVABILITY_ENABLED` | `true` | Master switch; `false` makes the module fully transparent |
| `A2AT_TRACE_ENABLED` / `A2AT_METRIC_ENABLED` / `A2AT_LOG_ENABLED` | `true` | Per-data-type switches; for example, metrics and logs keep working with traces switched off |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | unset | Data collection endpoint; when unset, records go to the console (joint-debugging mode) |
| `A2AT_CONSOLE_EXPORTER` | `true` | Set to `false` to turn off the console output of the joint-debugging mode (no output at all when no collection endpoint is configured) |
| `OTEL_SERVICE_NAME` (or `A2AT_SERVICE_NAME`) | `a2a-t-agent` | Service name (`A2AT_SERVICE_NAME` wins when both are set) |
| `A2AT_AGENT_ROLE` | unset | Process role marker (such as `client` / `server`), written into the resource attribute `agent.role` |
| `A2AT_EXPORTER_PROTOCOL` | `grpc` | Export protocol; `http/protobuf` (alias `http`) is also supported |
| `A2AT_EXTRACT_REQUEST` / `A2AT_EXTRACT_RESPONSE` | `false` | Whether to write the request/response message payload into the observability records (truncated per the same rule as the payload logs); reserved, takes effect with the protocol-layer module |
| `A2AT_LOGS_PAYLOAD_ENABLED` | `false` | Whether to include the message payload in the structured logs |
| `A2AT_LOGS_PAYLOAD_MAX_LENGTH` | `4096` | Maximum length (characters) of one payload entry; the excess is truncated and marked with `[truncated]` |
| `OTEL_INSTRUMENTATION_A2AT_SDK_ENABLED` | `true` | Hard switch; `false` disables all observability logic |

> Risk warning: with `A2AT_EXTRACT_REQUEST` / `A2AT_EXTRACT_RESPONSE` or `A2AT_LOGS_PAYLOAD_ENABLED` enabled, the request and response payloads (including the prompt content) enter the observability records and may contain sensitive information — use them only during joint debugging and keep them off in production; long payloads also increase the data volume significantly, so control them with `A2AT_LOGS_PAYLOAD_MAX_LENGTH`. For redaction, set a custom `payloadRedactor` function on the `A2ATObservabilityConfig` builder (redaction runs before truncation) and pass the config to `ObservabilitySetup.ensureConfigured(config)`.

### 1.7.5 Adding Observability Data in Business Code (Optional)

Beyond the automatic records, the SDK provides three additional entry points for use as needed:

**1. Add business attributes to the current span**

In business code, call `CurrentSpans.current()` to get a view of the currently active span and append custom attributes (for example, a business order number):

```java
import net.openan.a2at.sdk.observability.A2ATCurrentSpan;
import net.openan.a2at.sdk.observability.CurrentSpans;

A2ATCurrentSpan span = CurrentSpans.current();
if (span != null) {
    span.setAttribute("biz.order_id", orderId);
}
```

It returns `null` when observability is not integrated or no span is in progress; the caller just checks for `null`. The view also exposes the `traceId()` / `spanId()` of the current span for correlating business logs.

**2. Record a piece of business processing manually**

Use `A2ATSpan` to record the duration and attributes of a piece of business processing (try-with-resources; call `recordError` in the catch path so the span ends with an ERROR status):

```java
import net.openan.a2at.sdk.observability.A2ATSpan;

A2ATSpan span = new A2ATSpan("query-ne-config").open();
try (span) {
    span.setAttribute("ne.name", neName);
    queryNeConfig(neName);
} catch (RuntimeException e) {
    span.recordError(e);   // records the exception and ends the span with an ERROR status
    throw e;
}
```

A span opened inside a client/server call (or inside another `A2ATSpan`) is parented automatically into the same trace.

**3. Report business metrics and structured logs directly**

The negotiation rounds metric can also be reported from business code (terminal outcomes only: `accept` / `reject` / `abort`):

```java
import net.openan.a2at.sdk.observability.NegotiationMetrics;

NegotiationMetrics.reportRounds(negotiationId, "accept", totalRounds);
```

Structured JSON log events (carrying `trace_id` / `span_id` automatically when a span is active) are emitted through `ObservabilityLogs.logEvent(...)` on the logger `net.openan.a2at.sdk.observability`.

> The entry points above automatically become no-ops (producing no records) when the OpenTelemetry SDK is not on the classpath or the switches are off, so the business code needs no extra checks. In addition, `TracePropagation.inject(headers)` / `TracePropagation.extract(headers)` propagate the W3C `traceparent` identity over plain header maps for self-managed transports.

## 1.8 Configuration Item List

The sample configuration file provided by the SDK is `env.example`. Copy it to `client.env` / `server.env` and pass an explicit path, copy it to `./.env` for no-arg construction, or omit files and use same-named OS environment variables. File values override environment values, explicit empty file values do not fall back, and only the default file may be absent. The configuration items are described below:

| Configuration Item | Description |
| --- | --- |
| `A2AT_LANGUAGE` | Prompt resource language; built-in `zh-CN` and `en-US`, default `en-US` |
| `A2AT_PROMPT_SOURCE_TYPE` | Prompt resource source; supports `classpath` and `local_file`, default `classpath` |
| `A2AT_PROMPT_RESOURCE_LOCAL_ROOT_DIR` | Local prompt resource root directory; required in `local_file` mode — unset or non-existent paths fail fast at assembly time; business content (templates/slots/scenarios of Task-T/Notification-T/Authorization-T) is loaded from this root local-first with built-in fallback (`scenarios.json` may be omitted locally), while negotiation resources and LLM prompts are loaded from the classpath |
| `A2AT_INPUT_TEXT_MAX_CHARS` | Maximum number of characters for free-text inputs (FromText generation and message validation entry points); exceeding the limit fails fast with error code `input.text_too_long`, default `16384`; structured data that involves no LLM calls is not subject to this limit |
| `A2AT_LLM_PROVIDER` | LLM protocol type; currently only `openai` is supported |
| `A2AT_LLM_MODEL` | Model name |
| `A2AT_LLM_API_KEY` | LLM API key |
| `A2AT_LLM_BASE_URL` | LLM service address (OpenAI-compatible) |
| `A2AT_LLM_MAX_TOKENS` | Maximum number of generated tokens for structured completion calls; default `16384` (leaves room for a reasoning model's thinking plus the JSON object); `none`/`null` disables the cap and leaves the provider parameter unset; zero, negative and non-integer values are configuration errors |
| `A2AT_LLM_TEMPERATURE` | Sampling temperature; sample value `0`, provider default when left empty |
| `A2AT_LLM_TIMEOUT_SECONDS` | LLM request timeout in seconds; sample value `60`, provider default when left empty |
| `A2AT_LLM_TIMEOUT_RETRIES` | Extra attempts after a transport timeout; range 0-5, default `0` |
| `A2AT_LLM_RESPONSE_FORMAT` | Structured response mode; `json_schema` enforces the supplied schema, `json_object` is a portable fallback; default `json_schema` |
| `A2AT_LLM_EXTRA_BODY` | Optional provider-specific request fields as a JSON object, forwarded verbatim; not set when left empty |
| `A2AT_LLM_HISTORY_WINDOW` | Number of session history messages to keep, default `10` |
| `A2AT_LLM_REASONING_EFFORT` | Reasoning effort level; one of `none`/`minimal`/`low`/`medium`/`high`/`xhigh`, not set when left empty |
| `A2AT_LLM_DISABLE_SYSTEM_PROXY` | Whether to bypass the system HTTP proxy when accessing the LLM, default `false` |
| `A2AT_LLM_SSL_VERIFY` | Whether to verify the LLM endpoint TLS certificate chain and hostname; `false` disables both — prefer importing a trusted CA and use `false` only short-term in controlled environments, default `true` |
| `A2AT_LLM_SESSION_MAX_TOTAL` | Maximum total number of tracked sessions, default `300` |
| `A2AT_LLM_SESSION_MAX_PER_PROVIDER` | Maximum number of tracked sessions per provider, default `100` |
| `A2AT_LLM_MAX_ATTEMPTS` | Maximum number of attempts for retryable LLM steps; range 1-10 (out-of-range values are clamped), default `3` |
| `A2AT_LLM_DETAIL_LOG_ENABLED` | Whether to print the full LLM request/response payloads (no truncation), default `false`; enabling it may expose sensitive information or consume log space — use only in the DEBUG phase and keep disabled in production; timestamp/token/latency summary logs are emitted at DEBUG level on the dedicated logger `net.openan.a2at.sdk.llm.call`, see 1.6 |

## 1.8 Observability Integration Layer

Beyond the decorator seams, the observability modules expose integration-layer APIs for custom transports and hand-built wiring (spec §12). Module `a2a-t-observability` provides the runtime/setup core; module `a2a-t-observability-a2a` provides the a2a-java protocol decorators plus the manual call/propagation utilities. See `a2a-t-observability-a2a/README.md` for the decorator wiring and the mutual-exclusion statement against a2a-java extras.

### 1.8.1 Transport-Agnostic Client Call

For custom `ClientTransport` implementations that bypass the transport decorator, wrap ONE protocol call with `A2ATClientCalls.a2atClientCall(...)`; it produces the same span, attributes, parent chain and metrics as the decorator (both share `CallCore`). Use the manual try/catch/finally pattern when the error must be recorded — try-with-resources closes before `catch` can see the body exception:

```java
A2ATClientCall call = A2ATClientCalls.a2atClientCall("SendMessage")
        .headers(outboundHeaders)      // null (default) creates a self-managed map via call.getHeaders()
        .taskId(taskId).contextId(contextId).messageId(messageId).role(role)
        .extensions(extensions).partsCount(partsCount).transport("JSONRPC")
        .messageMetadata(metadata)     // feeds extension/negotiation/regex business attributes
        .attributes(extraAttrs)        // extra span attributes appended after the standard set
        .start();
try {
    // ... perform the actual protocol call carrying call.getHeaders() outbound
} catch (Exception e) {
    call.error(e);                     // close() then marks ERROR + recordException
    throw e;                           // (Cancellation -> ERROR "cancelled", no exception event)
} finally {
    call.close();                      // idempotent; metrics still recorded without a span
}
```

Parent chain: `headers["traceparent"]` > ambient current context > new root; an invalid traceparent falls through to ambient. Injection never overwrites an existing `traceparent` header; reusing the same headers map for the next call therefore chains the next span under the previous one — use a fresh map when you need parallel chains. Gates: master switch or `config.enabled=false` makes it a pure no-op (headers untouched, no span, no metrics); trace disabled skips span and injection but close still records metrics; span-creation failure degrades to a `null` span and the body still runs.

### 1.8.2 Traceparent Continuation

`A2ATSpan` continues a remote trace from a W3C traceparent, adds links, and reads its own traceparent back out:

```java
A2ATSpan span = new A2ATSpan("process", SpanKind.INTERNAL)
        .parentTraceparent(incomingTraceparent)   // strict W3C parse; invalid falls back to ambient
        .linkTraceparents(otherTp1, otherTp2)     // link continuation (invalid entries ignored)
        .open();
try {
    // ...
} finally {
    span.close();
}
String outbound = span.traceparent();             // 00-{tid}-{sid}-{01|00}; null before open
```

Parsing accepts exactly `00-{32hex}-{16hex}-{2hex}` (wrong version or all-zero ids rejected) and is gated by the master switch. `parentTraceparent` and `context(Context)` are mutually exclusive (both set -> `IllegalArgumentException`); resolution order is traceparent > explicit context > ambient.

### 1.8.3 Server Parent Resolution

`A2ATRequestHandlerDecorator` resolves the entry-span parent through a four-tier chain; each tier falls through on miss/invalid/exception:

1. **state headers** (v1.1 behavior): extracted from `ServerCallContext` state under the headers key (lowercase fallback probe);
2. **state carrier**: direct hit on `A2ATRequestHandlerDecorator.PARENT_TRACEPARENT_STATE_KEY` (`a2at.parent_traceparent`), then a one-level probe over state entries whose value is a nested map;
3. **provider**: `config.parentContextProvider.apply(context)`; the return value may be a traceparent string, `SpanContext`, or `Context` (normalized via `TracePropagation.coerceParentContext`);
4. **ambient**: nothing found -> no `setParent` (current context).

Without a configured provider the behavior is identical to v1.1. When the framework cannot fill request headers, put the inbound traceparent into the state carrier or supply a provider:

```java
A2ATObservabilityConfig config = A2ATObservabilityConfig.fromEnv().toBuilder()
        .parentContextProvider(ctx -> ((ServerCallContext) ctx).getState()
                .get("x-my-inbound-traceparent"))
        .build();
```

### 1.8.4 Lifecycle and Diagnostics

```java
ObservabilitySetup.setup("http://localhost:4317", "my-agent");  // or setup(endpoint, name, protocol)
// ... application runs ...
boolean ok = ObservabilitySetup.flush(5);                       // flush providers built by setup (default 5s)
ObservabilitySetup.shutdown();                                  // before exit; idempotent, never throws

OtelStatus status = ObservabilitySetup.otelStatus();            // configured / reason / providerOwner
```

The `protocol` parameter (null/blank -> env chain `A2AT_EXPORTER_PROTOCOL` > `OTEL_EXPORTER_OTLP_PROTOCOL` > grpc) overrides env. `OTEL_EXPORTER_OTLP_HEADERS` (`k1=v1,k2=v2`, malformed pairs skipped) or `builder.otlpHeaders(...)` (explicit wins) is applied to all six OTLP exporter builders. `flush`/`shutdown` are safe when nothing is configured and continue past per-provider failures with a WARN; `shutdown` is idempotent and does not reset the one-shot setup flag. `otelStatus()` reports four states: OTel absent, configured (`"sdk"`), user-installed provider detected (auto-config skipped, `"user"`), not yet configured. An endpoint with missing OTLP transport dependencies keeps all signals NoOp (WARN); an explicit `A2AT_CONSOLE_EXPORTER=true` falls back to console exporters.

### 1.8.5 Data Volume Control

| Control | Configuration | Semantics |
| --- | --- | --- |
| `-event` spans | env `A2AT_EVENT_SPAN_ENABLED` (default `true`) or `builder.eventSpanEnabled(false)` | Disables only `{name}-event` spans; events still reach callbacks and their logs still fire; entry/negotiation/push spans and metrics unaffected |
| Span filter | `builder.spanFilter((name, attrs) -> ...)` | Creation-time gate on an attribute snapshot (entry/event/negotiation/push/manual API); `false` skips span creation and header injection while business flow, logs and metrics continue; a throwing filter is treated as create (WARN) |
| Scope allowlist | `builder.scopeAllowlist("a2at-observability", ...)` | Provider-level: a non-empty allowlist without `a2at-observability` keeps the SDK trace signal off entirely (WARN); meters/logs unaffected |
| Sampler | `builder.sampler(Sampler.traceIdRatioBased(0.1))` | Passed through to the tracer provider built by setup (user-installed providers untouched) |

### 1.8.6 Integration Utilities

- **`A2ATPropagatingHttpClient`** (see the push wiring in `a2a-t-observability-a2a/README.md`): a propagating wrapper for any `A2AHttpClient`, injects `traceparent` + `a2at-task-id` immediately before each IO call without overwriting user-set headers; passes requests through untouched when OTel/trace is off. Task-id precedence: constructor `taskIdSupplier` > `TASK_ID_HOLDER` ThreadLocal > decorator pending injection. Wire it `A2ATPropagatingHttpClient(delegateClient)` -> `BasePushNotificationSender(store, propagatingClient, validator)` -> `A2ATPushSenderDecorator(sender, store, config, propagatingClient)` (4-arg ctor). Note one propagating client per sender: pending injection is instance-level state, so concurrent sends sharing one client instance may cross-attribute push headers.
- **`A2ATA2ATClientTransportWrapper`**: a `ClientTransportWrapper` SPI implementation (`net.openan.a2at.sdk.observability.a2a.A2ATA2ATClientTransportWrapper`). Shipping `META-INF/services/org.a2aproject.sdk.client.transport.spi.ClientTransportWrapper` with that class name lets the high-level `ClientBuilder` apply the decorator automatically via `ServiceLoader` (default `priority()` 0).

### 1.8.7 Semantic Attributes

- Unified on both ends: entry spans carry the full `gen_ai.agent.a2a.*` six-key set (`message_id`/`role` on server too);
- New keys: `gen_ai.agent.a2at.template.uri` (from message metadata, exact key `templateUri` first, then any lowercased key ending with `templateuri`; empty/non-string rejected) and `gen_ai.agent.a2at.negotiation.type` (mapped from the template uri containing `information-negotiation` / `target-negotiation` / `feasibility-negotiation` to INFORMATION / TARGET / FEASIBILITY); mounted on the request side of both ends (response side not mounted);
- **attributeProvider**: `builder.attributeProvider((spanName, attrs) -> extraMap)` — invoked at span creation with a request-attribute snapshot (server: `requestAttributes` output; client: the client-call attribute snapshot); returned entries are appended to the span. No raw span is exposed (maps only); exceptions and non-Map returns are ignored with a WARN (span never lost).

