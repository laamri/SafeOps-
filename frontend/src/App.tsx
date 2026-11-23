import './tiko.css';
import './workspace.css';
import './v2.css';
import { Route, Switch, useLocation } from 'wouter';
import { Landing } from './landing/Landing';
import { StaffLogin } from './org/StaffLogin';
import { OrgSpace } from './org/OrgSpace';
import { BookingPage, ManageAppointmentPage, PublicQueuePage, TicketPage } from './customer/CustomerPages';
import { PlatformConsole } from './platform/PlatformConsole';
import { ScenarioSwitcher } from './shared/ScenarioSwitcher';
import { Signup } from './signup/Signup';
import { FakeCheckout } from './billing/FakeCheckout';

/**
 * Routes by area. Customer pages are public: reached by a QR code or a link, never by an account.
 *   /                 landing          /signup/:step        signup flow
 *   /login, /app/:page                 organization space
 *   /q/:code          queue (QR)       /q/:code/rdv         book by email
 *   /t/:token         ticket           /rdv/:token          manage an appointment
 *   /platform/:page   platform console (SUPER_ADMIN, SUPPORT)
 */
const PROTOTYPE_PAGES = /^\/(q|t|rdv)(\/|$)/;

function PrototypePanel() {
  const [location] = useLocation();
  return PROTOTYPE_PAGES.test(location) ? <ScenarioSwitcher /> : null;
}

export default function App() {
  return (
    <>
    <Switch>
      <Route path="/" component={Landing} />
      <Route path="/login" component={StaffLogin} />
      <Route path="/signup">{() => <Signup step="type" />}</Route>
      <Route path="/signup/:step">{params => <Signup step={params.step} />}</Route>
      <Route path="/app">{() => <OrgSpace page="dashboard" />}</Route>
      <Route path="/app/:page">{params => <OrgSpace page={params.page} />}</Route>
      <Route path="/q/:code/rdv">{params => <BookingPage code={params.code} />}</Route>
      <Route path="/q/:code">{params => <PublicQueuePage code={params.code} />}</Route>
      <Route path="/t/:token">{params => <TicketPage token={params.token} />}</Route>
      <Route path="/rdv/:token">{params => <ManageAppointmentPage token={params.token} />}</Route>
      <Route path="/billing/checkout/fake" component={FakeCheckout} />
      <Route path="/platform">{() => <PlatformConsole page="organizations" />}</Route>
      <Route path="/platform/:page">{params => <PlatformConsole page={params.page} />}</Route>
      <Route><Landing /></Route>
    </Switch>
    {/* PROTOTYPE only, on the pages that still use the prototype store (the customer pages) */}
    <PrototypePanel />
    </>
  );
}
