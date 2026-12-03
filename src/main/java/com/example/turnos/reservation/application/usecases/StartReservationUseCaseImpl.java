package com.example.turnos.reservation.application.usecases;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.UUID;

import com.example.turnos.availability.domain.model.AgendaZone;
import com.example.turnos.availability.domain.model.AvailabilityHorizon;
import com.example.turnos.availability.domain.model.ScheduleSlots;
import com.example.turnos.availability.domain.model.Slot;
import com.example.turnos.catalog.domain.model.ProfessionalAgenda;
import com.example.turnos.catalog.domain.ports.out.CatalogClientPort;
import com.example.turnos.reservation.application.exception.ReservationException;
import com.example.turnos.reservation.application.exception.ReservationProcessConflictException;
import com.example.turnos.reservation.domain.model.ConfirmationResult;
import com.example.turnos.reservation.domain.model.HoldResult;
import com.example.turnos.reservation.domain.model.ReservationProcess;
import com.example.turnos.reservation.domain.model.ReservationStatus;
import com.example.turnos.reservation.domain.model.ReservationTrigger;
import com.example.turnos.reservation.domain.ports.in.StartReservationUseCase;
import com.example.turnos.reservation.domain.ports.out.HoldPort;
import com.example.turnos.reservation.domain.ports.out.ReservationProcessRepository;
import com.example.turnos.user.domain.model.User;
import com.example.turnos.user.domain.ports.out.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class StartReservationUseCaseImpl implements StartReservationUseCase {

	// El usuario y la agenda son de otras features sin reglas propias sobre estas lecturas: se usan sus
	// puertos de salida (ADR-0062).
	private final UserRepository userRepository;
	private final CatalogClientPort catalogClientPort;
	private final ReservationProcessRepository reservationProcessRepository;
	private final HoldPort holdPort;
	private final AvailabilityHorizon availabilityHorizon;
	private final Clock clock;

	// El orden es el de CU-04, pasos 3 a 6: todo lo que se puede rechazar sin la cátedra se rechaza
	// antes de guardar nada. Si el catálogo no responde, su excepción sigue de largo y no se inicia la
	// reserva (3a).
	// No hay una transacción alrededor: cada guardado se confirma solo, para que el proceso quede en la
	// base antes de llamar a la cátedra y no se tenga la base ocupada mientras se espera la respuesta.
	@Override
	public ReservationProcess startReservation(String login, Long professionalId, LocalDate date, LocalTime startTime) {
		ZonedDateTime now = ZonedDateTime.now(clock.withZone(AgendaZone.ZONE));
		if (!availabilityHorizon.includes(date, now.toLocalDate())) {
			throw new ReservationException(ReservationException.Code.DATE_OUT_OF_RANGE, "Date " + date
					+ " must be between " + now.toLocalDate() + " and " + availabilityHorizon.lastDay(now.toLocalDate()));
		}
		// El login sale del JWT ya validado: si no existe, es un error interno, no del usuario.
		User user = userRepository.findByLogin(login)
				.orElseThrow(() -> new IllegalStateException("Authenticated user not found"));
		// Atajo para el caso normal, antes de consultar al catálogo (CU-04, 2a). La garantía ante dos
		// pedidos simultáneos la da la base al guardar el proceso (ADR-0024, ADR-0070).
		if (reservationProcessRepository.existsActiveByUserId(user.getId())) {
			throw new ReservationException(ReservationException.Code.ACTIVE_RESERVATION_EXISTS,
					"User " + login + " already has an active reservation");
		}
		// paso los checks locales, ahora contra catalogo-service
		// ver si el profesional existe, y si esta habilitado
		ProfessionalAgenda agenda = catalogClientPort.getProfessionalAgenda(professionalId)
				.orElseThrow(() -> new ReservationException(ReservationException.Code.PROFESSIONAL_NOT_FOUND,
						"Could not find professional with id: " + professionalId));
		if (!agenda.isEnabled()) {
			throw new ReservationException(ReservationException.Code.PROFESSIONAL_DISABLED,
					"Professional " + professionalId + " is disabled");
		}
		// ver si la agenda tiene disponible el slot
		Slot slot = findSlot(agenda, date, startTime, now);

		ReservationProcess process = reservationProcessRepository.create(ReservationProcess.builder()
				.id(UUID.randomUUID())
				.userId(user.getId())
				.status(ReservationStatus.STARTED)  // estado STARTED
				.professionalId(agenda.getId())
				.professionalFirstName(agenda.getFirstName())
				.professionalLastName(agenda.getLastName())
				.appointmentDate(date)
				.startTime(slot.getStartTime())
				.endTime(slot.getEndTime())
				.build());
		ReservationProcess held = requestHold(process, user);  //solicita el hold a la catedra
		if (held.getStatus() != ReservationStatus.HELD) {
			return held;
		}
		return confirmHold(held, user);  // queda en AWAITING_REQUEST esperando el telefono (lo solicita Kafka)
	}

	// El slot tiene que salir de la agenda vigente para ese día, con la misma regla que la
	// disponibilidad (ADR-0015). Para hoy, uno que ya empezó tampoco vale: se rechaza acá, sin
	// preguntarle a la cátedra, igual que la disponibilidad no lo ofrece (ADR-0016).
	private Slot findSlot(ProfessionalAgenda agenda, LocalDate date, LocalTime startTime, ZonedDateTime now) {
		boolean today = date.equals(now.toLocalDate());
		return ScheduleSlots.ofDay(agenda, date).stream()
				.filter(slot -> slot.getStartTime().equals(startTime))
				.filter(slot -> !today || !slot.getStartTime().isBefore(now.toLocalTime()))
				.findFirst()
				.orElseThrow(() -> new ReservationException(ReservationException.Code.INVALID_SLOT,
						"Slot " + date + " " + startTime + " is not available in the agenda of professional "
								+ agenda.getId()));
	}

	// Con el hold creado se guardan sus identificadores y pasa a HELD antes de seguir (ADR-0022). Si no
	// se creó, por un rechazo o porque la cátedra no respondió, el proceso termina en FAILED con el
	// motivo y el usuario puede volver a intentar (CU-04 5a y 5b, ADR-0028, ADR-0069).
	private ReservationProcess requestHold(ReservationProcess process, User user) {
		HoldResult result = holdPort.createHold(process.getProfessionalId(), process.getAppointmentDate(),
				process.getStartTime(), user.getExternalPatientId());
		if (result.isCreated()) {
			process.apply(ReservationTrigger.HOLD_CREATED);
			process.setHoldId(result.getHold().getHoldId());
			process.setReservationProcessId(result.getHold().getReservationProcessId());
			process.setExpiresAt(result.getHold().getExpiresAt());
		} else {
			process.apply(ReservationTrigger.HOLD_FAILED);
			process.setFailureReason(result.getFailureReason());
		}
		return save(process);
	}

	// La confirmación no necesita nada del usuario: va enseguida del hold (ADR-0019), con los datos del
	// paciente que ya tiene el servicio. Si no hubo respuesta, el proceso queda en HELD sin cambios: la
	// cátedra pudo haberla recibido y no se puede cerrar como fallido (ADR-0029).
	private ReservationProcess confirmHold(ReservationProcess process, User user) {
		ConfirmationResult result = holdPort.confirmHold(process.getHoldId(), user.getExternalPatientId(),
				user.getFirstName(), user.getLastName());
		if (result.getOutcome() == ConfirmationResult.Outcome.NO_RESPONSE) {
			return process;
		}
		applyConfirmation(process, result);
		try {
			return save(process);
		} catch (ReservationProcessConflictException e) {
			return saveOverTheLatest(process, result);
		}
	}

	// Cambia el proceso según la respuesta de la confirmación. Devuelve false si el disparador no vale
	// desde el estado actual.
	private boolean applyConfirmation(ReservationProcess process, ConfirmationResult result) {
		switch (result.getOutcome()) {
			case ACCEPTED -> {
				if (!process.apply(ReservationTrigger.CONFIRMATION_ACCEPTED)) {
					return false;
				}
				// Una confirmación repetida no trae el vencimiento: sigue valiendo el del hold.
				if (result.getExpiresAt() != null) {
					process.setExpiresAt(result.getExpiresAt());
				}
			}
			case EXPIRED -> {
				if (!process.apply(ReservationTrigger.CONFIRMATION_EXPIRED)) {
					return false;
				}
				process.setFailureReason(result.getFailureReason());
			}
			case REJECTED -> {
				if (!process.apply(ReservationTrigger.CONFIRMATION_REJECTED)) {
					return false;
				}
				process.setFailureReason(result.getFailureReason());
			}
			case NO_RESPONSE -> {
				return false;
			}
		}
		return true;
	}

	// El proceso cambió mientras se esperaba la respuesta: la cátedra publicó un evento antes de que
	// llegara el 202 y el consumidor ya lo aplicó (CU-04, 8a). La respuesta no pisa ese avance: se relee
	// el proceso y se le aplica la respuesta solo si todavía tiene transición. Un 202 sobre un proceso que
	// ya espera el teléfono no la tiene, así que no hay retroceso (ADR-0023, ADR-0068).
	private ReservationProcess saveOverTheLatest(ReservationProcess stale, ConfirmationResult result) {
		ReservationProcess latest = reservationProcessRepository.findById(stale.getId())
				.orElseThrow(() -> new IllegalStateException("Reservation process " + stale.getId() + " disappeared"));
		if (applyConfirmation(latest, result)) {
			return save(latest);
		}
		return latest;
	}

	private ReservationProcess save(ReservationProcess process) {
		return reservationProcessRepository.update(process.getId(), process)
				.orElseThrow(() -> new IllegalStateException("Reservation process " + process.getId() + " disappeared"));
	}

}
