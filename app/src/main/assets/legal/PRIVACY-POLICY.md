Pumping Tracker Privacy Policy

Effective date: [Publication date]

1. Overview

Pumping Tracker is a free, advertisement-free, local-first Android application developed and maintained by an independent developer operating under the Voidpoint name in the United States.

Pumping Tracker is designed to allow caregivers to record and manage information without requiring a conventional user account or centralized health record storage.

This policy explains what information the application processes, what information the developer-operated synchronization service receives, how that information is used, and the choices available to you.

Additional disclosures concerning health-related information are provided in the separate Pumping Tracker Consumer Health Data Privacy Policy.

Privacy inquiries may be directed to support@voidpoint.us.

2. Information stored on your device

Depending on the features you use and the information you provide, Pumping Tracker may store:

- Breast milk pumping records.
- Infant feeding records.
- Milk inventory and storage information.
- Dates, times, durations, quantities and related calculations.
- Child and caregiver profile information.
- Formula information and user-entered notes.
- Reminders, preferences and application settings.
- Device identities, synchronization configuration and related technical information.

Information may originate from your manual entries, imported records, calculations performed by the application, or information received from an authorized paired device.

Readable tracking records are maintained on user-controlled devices. The developer does not operate a centralized database of readable tracking records.

You are not required to provide your legal name, email address, telephone number or other conventional account information to use the application's ordinary tracking functionality.

3. Network communication

Ordinary tracking functionality does not require an internet connection.

When synchronization is disabled, Pumping Tracker does not initiate network communication during ordinary application use, except when you explicitly request a network operation, such as testing a configured relay server.

When synchronization is enabled, the application may initiate network communication while open or in the background to establish connections, exchange records, check for updates and recover interrupted synchronization.

Android, device manufacturers, application distribution services and other installed software may independently communicate over the network. Those activities are not controlled by Pumping Tracker.

4. Optional synchronization

Synchronization allows authorized caregivers to exchange tracking information between their devices.

Depending on your configuration, synchronization may use direct network connections, the developer-operated remote relay, or a user-selected remote relay.

Synchronization is optional. You may use the application without enabling it.

Synchronization messages are end-to-end encrypted between trusted devices. The developer-operated relay is not provided with the cryptographic keys necessary to decrypt the contents of those messages.

End-to-end encryption protects message contents but does not conceal all information associated with network communication, registration or message delivery.

When pairing devices, you authorize the supported exchange of information between those devices. You should only pair with devices and individuals you trust to receive the information contained in your records.

Information already delivered to another device may remain accessible on that device after synchronization is disabled or the devices are unpaired.

5. Developer-operated remote relay

The default remote synchronization service uses the Authenticated Relay Queue System (ARQS), available through arqs.voidpoint.us.

ARQS is a general-purpose authenticated message relay. It temporarily receives and stores messages so that authorized recipient devices can retrieve them when available.

When you use the developer-operated relay, the service may process:

- Randomly generated node and endpoint identifiers.
- Authentication credential verification information.
- Registration timestamps and status.
- Node names, endpoint information and related configuration.
- Routing relationships and linking information.
- End-to-end encrypted message contents.
- Message identifiers, sizes, timestamps and delivery status.
- Network information, including IP addresses.
- Operational, diagnostic and security logs.

This information originates from participating devices, network requests and records generated during operation of the relay.

It is processed to:

- Authenticate registered devices.
- Establish and maintain authorized communication routes.
- Receive, queue and deliver synchronization messages.
- Prevent unauthorized access and service abuse.
- Diagnose technical problems.
- Maintain the reliability and security of the service.
- Fulfill applicable legal obligations.

Some relay information may be associated with a particular device or registration. Random identifiers and encrypted messages should not be understood to mean that all relay information is legally anonymous.

The developer does not use relay information to infer users' medical conditions, create advertising profiles or sell information about users.

6. Third-party infrastructure

The developer-operated relay uses Cloudflare infrastructure to provide public HTTPS connectivity.

Cloudflare may process network information, request information and other technical information necessary to provide connectivity and security services.

Pumping Tracker's application-layer encryption is independent of the HTTPS connection. The relay and its connectivity infrastructure are not provided with the keys necessary to decrypt end-to-end encrypted synchronization contents.

Information about Cloudflare's privacy practices is available at:

https://www.cloudflare.com/privacypolicy/

If you configure a different relay server, that server may be operated by you or another party. Its metadata collection, retention, security and availability practices may differ from those of the default relay.

The developer does not control independently operated relay servers.

If you download Pumping Tracker through GitHub or another distribution service, that service may independently process information relating to your download or use of its website.

7. Disclosure of information

Information processed by the developer-operated service may be made available to infrastructure providers as necessary to operate and secure the service.

Synchronization information is transmitted to the devices you have authorized to receive it.

Information may also be disclosed where legally required, subject to applicable privacy, confidentiality and other legal protections.

The developer cannot provide readable synchronization message contents that the developer does not possess or have the cryptographic ability to decrypt.

Pumping Tracker does not contain advertising. The developer does not sell personal information or consumer health information, share such information for targeted advertising, or use tracking information to create advertising profiles.

8. Information retention

Local records

Tracking records remain on participating devices until removed by the user, replaced through supported application functionality, or lost through device failure, application removal or another event affecting local storage.

You may independently retain exported records or backups.

Queued relay messages

Unacknowledged messages on the developer-operated relay expire 30 days after submission and are removed through the relay's cleanup process.

Acknowledged messages are removed from the active delivery queue and associated active database records.

Retransmitted messages may have independent submission and expiration times.

Relay registrations

Relay registrations and certain associated authentication, linking and routing records do not currently expire automatically because of inactivity.

Disabling synchronization, unpairing devices, clearing application data or uninstalling Pumping Tracker does not necessarily delete an existing relay registration.

Operational logs

The developer-operated relay maintains operational and security logs that may contain registration identifiers, IP addresses, timestamps and other technical information.

These logs do not currently have a fixed automatic retention period.

Information is subject to applicable deletion obligations and any retention necessary for security, legal compliance or the resolution of legitimate disputes.

Backups and residual information

The developer-operated relay does not currently maintain scheduled database backups.

Deletion from an active database does not necessarily mean that every residual copy in storage, operational logs or underlying infrastructure has been immediately overwritten.

Information subject to applicable deletion requirements will be handled in accordance with those requirements.

9. Your privacy choices and rights

You may:

- Use Pumping Tracker without enabling synchronization.
- Disable synchronization and cease ordinary synchronization communication.
- Choose which devices you authorize to receive tracking information.
- Choose between the available synchronization methods.
- Manage, correct, delete or export tracking records using supported application functionality.
- Contact the developer concerning information held by the developer-operated service.

Depending on applicable law, you may also have rights to:

- Confirm whether personal or consumer health information is being processed.
- Access and obtain a copy of information concerning you.
- Correct inaccurate information.
- Request deletion.
- Receive information about recipients of your information.
- Withdraw consent where processing relies on consent.
- Appeal a decision concerning a privacy request.

To submit a request, contact support@voidpoint.us.

Privacy requests do not require the creation of a conventional user account.

10. Authentication of privacy requests

Pumping Tracker does not maintain a conventional account database connecting relay registrations to users' real-world identities.

To protect users from unauthorized disclosure or deletion, the developer may need to establish which registration a request concerns and whether the requester is authorized to act on it.

A public registration identifier, device name, screenshot or IP address may help identify a registration but does not necessarily establish ownership or authorization.

The developer may request additional information reasonably necessary to authenticate a request, preferably using secure cryptographic authentication where available.

Please do not send passwords, API keys, encryption keys, recovery secrets or unnecessary health information by ordinary email.

If a request cannot reasonably be authenticated, the developer may decline to disclose or delete the relevant information where permitted by applicable law.

The developer will explain the decision and provide information about any available appeal or recovery process.

11. Privacy request responses and appeals

The developer will respond to privacy requests without undue delay and within the deadlines required by applicable law.

The ordinary response target is 45 days after receipt, or sooner when a shorter legal deadline applies.

Where permitted by law, additional time may be necessary. If an extension is taken, the requester will be informed of the extension and its reason within the applicable initial response period.

Authenticated deletion requests will be completed within applicable statutory deletion deadlines.

If a request is denied, you may submit an appeal by emailing support@voidpoint.us with the subject "Privacy Request Appeal."

The developer will explain the outcome and, where applicable, provide information about contacting the relevant privacy regulator or Attorney General.

You will not be denied ordinary local tracking functionality merely for exercising applicable privacy rights.

12. Uninstallation and deletion limitations

Uninstalling Pumping Tracker or clearing its application data may destroy the locally stored credentials needed to authenticate an existing relay registration.

The developer cannot reliably detect application uninstallation or automatically perform server-side deregistration when it occurs.

If you intend to stop using the hosted relay, you should request deletion of the relevant relay information before uninstalling the application or destroying its credentials.

If credentials have already been lost, you may still contact the developer. However, the absence of a conventional account system may limit the ability to establish ownership of a particular registration.

Deleting information from the developer-operated relay does not automatically remove:

- Tracking records stored locally on your device.
- Copies already delivered to another caregiver's device.
- Backups or exports stored outside the application.
- Information held by independently operated relay servers.

The developer will fulfill applicable obligations concerning information held by its own infrastructure and service providers.

Nothing in this section limits rights that cannot lawfully be restricted.

13. Children's information

Pumping Tracker is intended for adult caregivers rather than independent use by children.

Adult caregivers may record information concerning children in their care. That information is subject to the local storage, optional synchronization and privacy protections described in this policy.

If you believe that a child has independently provided personal information through the service, you may contact support@voidpoint.us.

14. Support correspondence

If you contact the developer, the developer receives the email address and information you voluntarily include in your correspondence.

Support information may be used to respond to inquiries, investigate reported problems, administer privacy requests and maintain records necessary for legitimate operational or legal purposes.

Support correspondence is separate from ordinary application registration and synchronization.

Please avoid including sensitive health records unless they are necessary to resolve your inquiry.

15. Security and security incidents

Pumping Tracker uses technical safeguards intended to protect tracking information, device identities and synchronization communications.

You should protect your devices, exported files and credentials against unauthorized access.

No software or communications system can guarantee absolute security.

If a security incident occurs, the developer will investigate and provide notifications to affected individuals, regulators or other parties as required by applicable law.

Where direct contact information is unavailable, legally permitted alternative notification methods may be used.

16. Changes to this policy

The current version and effective date of this policy will be available through the project's public documentation.

The developer may update this policy to reflect changes in functionality, infrastructure, retention practices or legal requirements.

Material changes will be communicated as required by applicable law.

Where additional consent is legally required for a new processing activity, it will be obtained before that activity begins.

Continued use of the application does not replace consent where specific affirmative consent is required.

17. Contact

For support, privacy inquiries, deletion requests or appeals:

Email: support@voidpoint.us

Pumping Tracker is independently maintained under the Voidpoint name.