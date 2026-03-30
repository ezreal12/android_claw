---
description: Create technical implementation plan with Spec Kit - Define how to build it
---

Use Spec Kit to create a technical implementation plan. This defines the technical approach, architecture decisions, and technology stack.

Execute the following command:
```bash
specify plan "$PROMPT"
```

Where $PROMPT should include:
- Technology stack and frameworks
- Architecture patterns
- Database design
- API design
- Security approach
- Integration points

Example:
```bash
specify plan "Use FastAPI with SQLAlchemy ORM, PostgreSQL database with separate schemas per microservice, JWT authentication using python-jose, RESTful API design with versioning, Docker containers for deployment, and pytest for testing."
```
