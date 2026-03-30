---
description: Create project constitution with Spec Kit - Define project principles, standards, and guidelines
---

Use Spec Kit to create or update the project constitution. The constitution defines the core principles, standards, and guidelines for the project.

Execute the following command:
```bash
specify constitution "$PROMPT"
```

Where $PROMPT should contain:
- Code quality principles
- Testing standards
- User experience guidelines
- Performance requirements
- Security principles
- Architecture guidelines

Example:
```bash
specify constitution "Create principles focused on code quality with 600 line file limit, testing standards using curl for backend and Chrome DevTools for frontend, user experience consistency with shadcn/ui, and performance requirements with real data only (no mocks)."
```
