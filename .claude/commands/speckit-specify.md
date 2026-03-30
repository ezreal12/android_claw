---
description: Create feature specification with Spec Kit - Define what needs to be built
---

Use Spec Kit to create a detailed feature specification. This defines what needs to be built, including functional requirements, user stories, and acceptance criteria.

Execute the following command:
```bash
specify specify "$PROMPT"
```

Where $PROMPT should describe:
- Feature overview and purpose
- Functional requirements
- User interactions
- Expected behavior
- Acceptance criteria

Example:
```bash
specify specify "Build a REST API for user management with authentication using JWT, CRUD operations for user profiles, role-based access control with admin/user roles, and email verification for new registrations."
```
