package org.openmrs.module.labonfhir.api.hivfollowup;

import org.hibernate.proxy.HibernateProxy;
import org.openmrs.Order;

/**
 * Orders as loaded by Hibernate can be lazy proxies of the base class Order, so
 * "instanceof DrugOrder/TestOrder" is false for them even when the row is a drug or test order.
 * Seen on eRegister: the Viral Load (a test_order row) came back from Encounter.getOrders() as an
 * Order proxy.
 */
final class Orders {
	
	private Orders() {
	}
	
	static Order unproxy(Order order) {
		if (order instanceof HibernateProxy) {
			return (Order) ((HibernateProxy) order).getHibernateLazyInitializer().getImplementation();
		}
		return order;
	}
}
