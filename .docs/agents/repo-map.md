# Repo Map

Load this when navigating unfamiliar modules.

## Key files by area

### Architecture and conventions
| Path | Purpose |
|------|---------|
| `.omp/AGENTS.md` | Canonical agent context: constraints, workflow |
| `docs/SPEC_INDEX.md` | Spec authority, categories, and update rules |
| `docs/SPECIFICATION.md` | Detailed technical spec, module breakdown, API contracts |
| `docs/UX_PATTERNS.md` | Canonical UI and navigation patterns |
| `docs/ROADMAP.md` | Product roadmap: themed builds and their order |
| `CONTRIBUTING.md` | Contributor guidelines |

### Core modules
| Path | Purpose |
|------|---------|
| `app/` | Entry point, Hilt DI, navigation, splash |
| `core/inference/` | LiteRT-LM engine wrapper, model manager |
| `core/voice/` | STT, TTS, voice mode, push-to-talk |
| `core/memory/` | Room-canonical memory, sqlite-vec cosine, Arctic Embed M v1.5 RAG pipeline |
| `core/wasm/` | Placeholder: Wasm deferred (ADR-0018), no runtime yet |
| `core/ui/` | Shared Compose components, Material 3 |
| `core/skills/` | SkillInterface, SkillRegistry, schema generation |
| `core/permissions/` | Capability registry, runtime permission repair, system Settings routes |
| `core/datetime/` | Date/time display settings and formatting |
| `core/model-availability/` | ModelAvailabilityState, StateBadge, ModelCard, gated-model status |
| `core/executorch/` | Shared ExecuTorch runtime: `.pte` load, typed tensors, output-shape assertions ([docs](../../docs/architecture/executorch-runtime.md)) |

### Acceptance modules
| Path | Purpose |
|------|---------|
| `acceptance/boot-restore/`, `acceptance/timer-cancel/` | Device acceptance tests |
| `acceptance/memory-eval/` | Memory evaluation app, scenarios and scorer ([docs](../../docs/testing/memory-eval.md)) |

### Feature modules
| Path | Purpose |
|------|---------|
| `feature/chat/` | Chat screen, conversation list, ChatViewModel |
| `feature/settings/` | Memory management, skill store, model info |
| `feature/onboarding/` | ~~First-launch model download~~ (dormant) |
| `feature/widget/` | Glance homescreen widget, VoiceCommandActivity |
| `feature/convert/` | Text conversion utilities |

### Documentation
| Path | Purpose |
|------|---------|
| `docs/SPEC_INDEX.md` | First stop for spec authority and update rules |
| `docs/specs/` | Subsystem behaviour specs, such as permissions UX |
| `docs/` | Specs, testing docs, planning, and operational guides |
| `docs/research/` | Technical research and draft design documents |
| `docs/testing/` | Test specifications, evidence schemas, and outcomes |
| `memory://root/` | Project memory (MEMORY.md, memory_summary.md) |

### Scripts and config
| Path | Purpose |
|------|---------|
| `gradle/libs.versions.toml` | Version catalog |
| `settings.gradle.kts` | Module configuration |
| `scripts/download-models.sh` | Download model weights from HuggingFace |
